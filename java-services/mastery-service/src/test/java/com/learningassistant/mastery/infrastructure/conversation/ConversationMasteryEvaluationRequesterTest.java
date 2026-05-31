package com.learningassistant.mastery.infrastructure.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.InternalAiJobResponse;
import com.learningassistant.mastery.application.MasteryEvaluationBatch;
import com.learningassistant.mastery.domain.LearningEvent;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ConversationMasteryEvaluationRequesterTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void postsScheduledMasteryEvaluationUsingGeneratedContractPayload() throws IOException {
        AtomicReference<String> requestMethod = new AtomicReference<>("");
        AtomicReference<Map<String, Object>> requestBody = new AtomicReference<>(Map.of());
        Contracts.ApiRequest apiRequest = Contracts.buildRequest(Contracts.InternalApiOperations.START_MASTERY_EVALUATION);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(apiRequest.path(), exchange -> {
            requestMethod.set(exchange.getRequestMethod());
            requestBody.set(objectMapper.readValue(
                    exchange.getRequestBody().readAllBytes(),
                    new TypeReference<Map<String, Object>>() {}
            ));
            byte[] body = objectMapper.writeValueAsBytes(Map.of(
                    "status", "pending",
                    "job_id", "mastery-job-1",
                    "request_id", "req-master-1",
                    "retryable", true,
                    "retry_after_ms", 75
            ));
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        var requester = new ConversationMasteryEvaluationRequester(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                800,
                HttpClient.newHttpClient(),
                objectMapper
        );

        requester.requestEvaluation(batch());

        assertThat(requestMethod).hasValue(apiRequest.method());
        assertThat(requestBody.get())
                .containsEntry("user_id", "user-1")
                .containsEntry("session_id", "session-1")
                .containsEntry("subject_id", "data-structure")
                .containsEntry("question", "Evaluate mastery for scheduled learning events")
                .containsEntry("client_request_id", "scheduled-mastery:user-1:data-structure:event-1")
                .doesNotContainKeys("userId", "sessionId", "subjectId", "clientRequestId");

        Map<String, Object> payload = mapValue(requestBody.get().get("payload"));
        assertThat(payload).containsEntry("trigger_source", "mastery-service-scheduler");
        assertThat(listValue(payload.get("consumed_signal_ids"))).containsExactly("event-1");

        List<?> learningEvents = (List<?>) payload.get("learning_events");
        assertThat(learningEvents).hasSize(1);
        Map<String, Object> event = mapValue(learningEvents.getFirst());
        assertThat(event)
                .containsEntry("id", "event-1")
                .containsEntry("event_type", Contracts.LearningEventTypes.EVIDENCE_USED)
                .containsEntry("user_id", "user-1")
                .containsEntry("subject_id", "data-structure")
                .containsEntry("concept_id", "queue")
                .containsEntry("hash_key", "event-hash-1");
    }

    @Test
    void rejectsResponseThatDoesNotMatchGeneratedInternalJobContract() throws IOException {
        Contracts.ApiRequest apiRequest = Contracts.buildRequest(Contracts.InternalApiOperations.START_MASTERY_EVALUATION);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(apiRequest.path(), exchange -> {
            byte[] body = "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        var requester = new ConversationMasteryEvaluationRequester(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                800,
                HttpClient.newHttpClient(),
                objectMapper
        );

        assertThatThrownBy(() -> requester.requestEvaluation(batch()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("invalid mastery evaluation trigger response");
    }

    @Test
    void validatesGeneratedInternalAiJobResponseContract() {
        var requester = new ConversationMasteryEvaluationRequester(
                "http://127.0.0.1:1",
                800,
                HttpClient.newHttpClient(),
                objectMapper
        );
        Contracts.ApiRequest apiRequest = Contracts.buildRequest(Contracts.InternalApiOperations.START_MASTERY_EVALUATION);

        assertThat(apiRequest.successStatuses()).containsExactly(200);
        assertThat(requester.accepted(apiRequest, 200, new InternalAiJobResponse(
                null,
                "job-1",
                "req-1",
                null,
                75,
                true,
                Contracts.InternalAiJobResponseStatuses.PENDING
        ))).isTrue();
        assertThat(requester.accepted(apiRequest, 202, new InternalAiJobResponse(
                null,
                "job-1",
                "req-1",
                null,
                75,
                true,
                Contracts.InternalAiJobResponseStatuses.PENDING
        ))).isFalse();
        assertThat(requester.accepted(apiRequest, 200, new InternalAiJobResponse(
                null,
                "job-1",
                "req-1",
                Map.of("partial", "payload"),
                75,
                true,
                Contracts.InternalAiJobResponseStatuses.PENDING
        ))).isFalse();
        assertThat(requester.accepted(apiRequest, 200, new InternalAiJobResponse(
                null,
                "job-1",
                "req-1",
                Map.of("final_answer", "done"),
                75,
                false,
                Contracts.InternalAiJobResponseStatuses.COMPLETED
        ))).isTrue();
        assertThat(requester.accepted(apiRequest, 200, new InternalAiJobResponse(
                null,
                "job-1",
                "req-1",
                null,
                75,
                false,
                Contracts.InternalAiJobResponseStatuses.COMPLETED
        ))).isFalse();
        assertThat(requester.accepted(apiRequest, 200, new InternalAiJobResponse(
                null,
                "job-1",
                "req-1",
                Map.of(),
                75,
                false,
                Contracts.InternalAiJobResponseStatuses.COMPLETED
        ))).isFalse();
        assertThat(requester.accepted(apiRequest, 200, new InternalAiJobResponse(
                null,
                "job-1",
                "req-1",
                null,
                75,
                false,
                Contracts.InternalAiJobResponseStatuses.PENDING
        ))).isFalse();
        assertThat(requester.accepted(apiRequest, 200, new InternalAiJobResponse(
                null,
                "",
                "req-1",
                null,
                75,
                true,
                Contracts.InternalAiJobResponseStatuses.PENDING
        ))).isFalse();
        assertThat(requester.accepted(apiRequest, 200, new InternalAiJobResponse(
                null,
                "job-1",
                "req-1",
                null,
                -1,
                true,
                Contracts.InternalAiJobResponseStatuses.PENDING
        ))).isFalse();
        assertThat(requester.accepted(apiRequest, 200, new InternalAiJobResponse(
                Map.of("code", "queued_with_error"),
                "job-1",
                "req-1",
                null,
                75,
                true,
                Contracts.InternalAiJobResponseStatuses.PENDING
        ))).isFalse();
        assertThat(requester.accepted(apiRequest, 200, new InternalAiJobResponse(
                Map.of("code", "completed_with_error"),
                "job-1",
                "req-1",
                Map.of("final_answer", "done"),
                75,
                false,
                Contracts.InternalAiJobResponseStatuses.COMPLETED
        ))).isFalse();
        assertThat(requester.accepted(apiRequest, 200, new InternalAiJobResponse(
                Map.of("code", "workflow_error"),
                "job-1",
                "req-1",
                null,
                75,
                false,
                Contracts.InternalAiJobResponseStatuses.FAILED
        ))).isFalse();
    }

    private MasteryEvaluationBatch batch() {
        return new MasteryEvaluationBatch(
                "user-1",
                "session-1",
                "data-structure",
                "Evaluate mastery for scheduled learning events",
                "scheduled-mastery:user-1:data-structure:event-1",
                List.of(learningEvent())
        );
    }

    private LearningEvent learningEvent() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("knowledge_point", "Queue");
        payload.put("session_id", "session-1");

        return new LearningEvent(
                "event-1",
                "qa.exposure",
                "user-1",
                "data-structure",
                "Queue",
                "",
                "",
                "queue",
                "Queue",
                "run-1",
                "event-hash-1",
                payload,
                Instant.parse("2026-01-01T00:00:00Z"),
                null
        );
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> mapValue(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private List<Object> listValue(Object value) {
        return (List<Object>) value;
    }
}
