package com.learningassistant.practice.infrastructure.mastery;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.AppendLearningEventsResponse;
import com.learningassistant.practice.domain.PracticeAttempt;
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

class MasteryLearningEventPublisherTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void postsPracticeAttemptLearningEventUsingGeneratedContractPayload() throws IOException {
        AtomicReference<String> requestMethod = new AtomicReference<>("");
        AtomicReference<Map<String, Object>> requestBody = new AtomicReference<>(Map.of());
        Contracts.ApiRequest apiRequest = Contracts.buildRequest(Contracts.InternalApiOperations.APPEND_LEARNING_EVENTS);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(apiRequest.path(), exchange -> {
            requestMethod.set(exchange.getRequestMethod());
            requestBody.set(objectMapper.readValue(
                    exchange.getRequestBody().readAllBytes(),
                    new TypeReference<Map<String, Object>>() {}
            ));
            byte[] body = objectMapper.writeValueAsBytes(Map.of(
                    "accepted", 1,
                    "inserted", 1,
                    "duplicates", 0
            ));
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(202, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        var publisher = new MasteryLearningEventPublisher(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                800,
                HttpClient.newHttpClient(),
                objectMapper,
                Runnable::run
        );

        publisher.publishPracticeAttempt(practiceAttempt());

        assertThat(requestMethod).hasValue(apiRequest.method());
        assertThat(requestBody.get()).containsOnlyKeys("events");

        List<Object> events = listValue(requestBody.get().get("events"));
        assertThat(events).hasSize(1);
        Map<String, Object> event = mapValue(events.getFirst());
        assertThat(event)
                .containsEntry("id", "attempt-1")
                .containsEntry("event_type", "practice_attempt_submitted")
                .containsEntry("user_id", "user-1")
                .containsEntry("subject_id", "data-structure")
                .containsEntry("concept_id", "tree-traversal")
                .containsEntry("graph_run_id", "")
                .containsEntry("hash_key", "practice_attempt:attempt-client-1")
                .containsKey("payload")
                .doesNotContainKeys("eventType", "userId", "subjectId", "conceptId", "graphRunId", "hashKey");

        Map<String, Object> payload = mapValue(event.get("payload"));
        assertThat(payload)
                .containsEntry("selected_option", "B")
                .containsEntry("correct_option", "A")
                .containsEntry("is_correct", false)
                .containsEntry("concept_id", "tree-traversal");
        assertThat(listValue(payload.get("weak_points"))).containsExactly("Tree traversal");
    }

    @Test
    void validatesGeneratedAppendLearningEventsResponseContract() {
        var publisher = new MasteryLearningEventPublisher(
                "http://127.0.0.1:1",
                800,
                HttpClient.newHttpClient(),
                objectMapper,
                Runnable::run
        );
        Contracts.ApiRequest apiRequest = Contracts.buildRequest(Contracts.InternalApiOperations.APPEND_LEARNING_EVENTS);

        assertThat(apiRequest.successStatuses()).containsExactly(202);
        assertThat(publisher.accepted(apiRequest, 202, 1, new AppendLearningEventsResponse(1, 0, 1))).isTrue();
        assertThat(publisher.accepted(apiRequest, 202, 1, new AppendLearningEventsResponse(1, 1, 0))).isTrue();
        assertThat(publisher.accepted(apiRequest, 200, 1, new AppendLearningEventsResponse(1, 1, 0))).isFalse();
        assertThat(publisher.accepted(apiRequest, 202, 1, new AppendLearningEventsResponse(2, 1, 1))).isFalse();
        assertThat(publisher.accepted(apiRequest, 202, 1, new AppendLearningEventsResponse(1, 0, 0))).isFalse();
        assertThat(publisher.accepted(apiRequest, 202, 1, new AppendLearningEventsResponse(null, 0, 0))).isFalse();
        assertThat(publisher.accepted(apiRequest, 202, 1, new AppendLearningEventsResponse(1, -1, 2))).isFalse();
    }

    private PracticeAttempt practiceAttempt() {
        Map<String, Object> questionSnapshot = new LinkedHashMap<>();
        questionSnapshot.put("question", "Which traversal visits root before child nodes?");
        questionSnapshot.put("knowledge_point", "Tree traversal");
        questionSnapshot.put("concept_id", "tree-traversal");
        questionSnapshot.put("correct_option", "A");

        return new PracticeAttempt(
                "attempt-1",
                "user-1",
                "session-1",
                "data-structure",
                "q1",
                questionSnapshot,
                "B",
                "A",
                false,
                Map.of("analysis_status", Contracts.PracticeAttemptAnalysisStatuses.QUEUED),
                "attempt-client-1",
                Instant.parse("2026-01-01T00:00:00Z")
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
