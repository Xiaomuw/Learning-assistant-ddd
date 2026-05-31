package com.learningassistant.conversation.infrastructure.mastery;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.AppendLearningEventsResponse;
import com.learningassistant.conversation.domain.ChatAsyncJob;
import com.learningassistant.conversation.domain.ChatJobStatus;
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

class HttpMasteryLearningEventPublisherTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void postsLearningEventsUsingGeneratedContractPayload() throws IOException {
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
                    "accepted", 2,
                    "inserted", 2,
                    "duplicates", 0
            ));
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(202, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        var publisher = new HttpMasteryLearningEventPublisher(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                800,
                HttpClient.newHttpClient(),
                objectMapper,
                Runnable::run
        );

        publisher.publishLearningEvents(chatJob("task-1", "user-1", "session-1", "data-structure"), rawLearningEvents());

        assertThat(requestMethod).hasValue(apiRequest.method());
        assertThat(requestBody.get()).containsOnlyKeys("events");

        List<Object> events = listValue(requestBody.get().get("events"));
        assertThat(events).hasSize(2);
        Map<String, Object> event = mapValue(events.getFirst());
        assertThat(event)
                .containsEntry("event_type", "mastery_updated")
                .containsEntry("user_id", "user-1")
                .containsEntry("subject_id", "data-structure")
                .containsEntry("concept_id", "queue")
                .containsEntry("graph_run_id", "task-1")
                .containsEntry("hash_key", "hash-1")
                .containsKey("payload")
                .doesNotContainKeys("eventType", "userId", "subjectId", "conceptId", "graphRunId", "hashKey");
        assertThat(String.valueOf(event.get("id"))).startsWith("ai_event_");

        Map<String, Object> payload = mapValue(event.get("payload"));
        assertThat(payload)
                .containsEntry("knowledge_point", "Queue")
                .containsEntry("subject_id", "data-structure")
                .containsEntry("concept_id", "queue")
                .containsEntry("hash_key", "hash-1");

        Map<String, Object> nextStepEvent = mapValue(events.get(1));
        assertThat(nextStepEvent)
                .containsEntry("id", "event-2")
                .containsEntry("event_type", "next_step_recommended")
                .containsEntry("user_id", "user-1")
                .containsEntry("graph_run_id", "task-1")
                .doesNotContainKeys("eventType", "userId", "graphRunId");
    }

    @Test
    void validatesGeneratedAppendLearningEventsResponseContract() {
        var publisher = new HttpMasteryLearningEventPublisher(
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
        assertThat(publisher.accepted(apiRequest, 202, 2, new AppendLearningEventsResponse(1, 0, 1))).isFalse();
        assertThat(publisher.accepted(apiRequest, 202, 1, new AppendLearningEventsResponse(1, 0, 0))).isFalse();
        assertThat(publisher.accepted(apiRequest, 202, 1, new AppendLearningEventsResponse(null, 0, 0))).isFalse();
        assertThat(publisher.accepted(apiRequest, 202, 1, new AppendLearningEventsResponse(1, -1, 2))).isFalse();
    }

    @Test
    void enrichesWorkerEventsWithDurableJobContextBeforePosting() throws IOException {
        AtomicReference<Map<String, Object>> requestBody = new AtomicReference<>(Map.of());
        Contracts.ApiRequest apiRequest = Contracts.buildRequest(Contracts.InternalApiOperations.APPEND_LEARNING_EVENTS);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(apiRequest.path(), exchange -> {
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

        var publisher = new HttpMasteryLearningEventPublisher(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                800,
                HttpClient.newHttpClient(),
                objectMapper,
                Runnable::run
        );

        publisher.publishLearningEvents(
                chatJob("job-context-1", "durable-user", "durable-session", "computer-network"),
                List.of(Map.of(
                        "eventType", "question.answered",
                        "userId", "forged-user",
                        "subjectId", "wrong-subject",
                        "payload", Map.of(
                                "knowledge_point", "HTTP",
                                "user_id", "payload-user",
                                "subject_id", "payload-subject",
                                "session_id", "payload-session"
                        )
                ))
        );

        List<Object> events = listValue(requestBody.get().get("events"));
        assertThat(events).hasSize(1);
        Map<String, Object> event = mapValue(events.getFirst());
        assertThat(event)
                .containsEntry("event_type", "question_answered")
                .containsEntry("user_id", "durable-user")
                .containsEntry("subject_id", "computer-network")
                .containsEntry("graph_run_id", "job-context-1");
        assertThat(String.valueOf(event.get("id"))).startsWith("ai_event_");

        Map<String, Object> payload = mapValue(event.get("payload"));
        assertThat(payload)
                .containsEntry("user_id", "durable-user")
                .containsEntry("subject_id", "computer-network")
                .containsEntry("notebook_id", "computer-network")
                .containsEntry("session_id", "durable-session")
                .containsEntry("knowledge_point", "HTTP");
    }

    @Test
    void legacyJobWithoutSubjectDefaultsInsteadOfTrustingWorkerEvent() throws IOException {
        AtomicReference<Map<String, Object>> requestBody = new AtomicReference<>(Map.of());
        Contracts.ApiRequest apiRequest = Contracts.buildRequest(Contracts.InternalApiOperations.APPEND_LEARNING_EVENTS);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(apiRequest.path(), exchange -> {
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

        var publisher = new HttpMasteryLearningEventPublisher(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                800,
                HttpClient.newHttpClient(),
                objectMapper,
                Runnable::run
        );

        publisher.publishLearningEvents(
                legacyChatJobWithoutSubject("legacy-job-1", "durable-user", "durable-session"),
                List.of(Map.of(
                        "eventType", "mastery.updated",
                        "subjectId", "forged-subject",
                        "payload", Map.of(
                                "knowledge_point", "HTTP",
                                "subject_id", "payload-subject",
                                "notebook_id", "payload-notebook"
                        )
                ))
        );

        List<Object> events = listValue(requestBody.get().get("events"));
        assertThat(events).hasSize(1);
        Map<String, Object> event = mapValue(events.getFirst());
        assertThat(event)
                .containsEntry("user_id", "durable-user")
                .containsEntry("subject_id", "data-structure");
        assertThat(mapValue(event.get("payload")))
                .containsEntry("subject_id", "data-structure")
                .containsEntry("notebook_id", "data-structure")
                .containsEntry("session_id", "durable-session");
    }

    @Test
    void normalizesLegacyAliasesToGeneratedTypesAndDropsUnknownEvents() throws IOException {
        AtomicReference<Map<String, Object>> requestBody = new AtomicReference<>(Map.of());
        Contracts.ApiRequest apiRequest = Contracts.buildRequest(Contracts.InternalApiOperations.APPEND_LEARNING_EVENTS);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(apiRequest.path(), exchange -> {
            requestBody.set(objectMapper.readValue(
                    exchange.getRequestBody().readAllBytes(),
                    new TypeReference<Map<String, Object>>() {}
            ));
            byte[] body = objectMapper.writeValueAsBytes(Map.of(
                    "accepted", 2,
                    "inserted", 2,
                    "duplicates", 0
            ));
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(202, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        var publisher = new HttpMasteryLearningEventPublisher(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                800,
                HttpClient.newHttpClient(),
                objectMapper,
                Runnable::run
        );

        publisher.publishLearningEvents(
                chatJob("job-aliases-1", "durable-user", "durable-session", "computer-network"),
                List.of(
                        Map.of(
                                "id", "legacy-qa",
                                "eventType", "qa.exposure",
                                "payload", Map.of("knowledge_point", "HTTP")
                        ),
                        Map.of(
                                "id", "legacy-practice",
                                "event_type", "practice-attempt",
                                "user_id", "u1",
                                "payload", Map.of("knowledge_point", "TCP")
                        ),
                        Map.of(
                                "id", "unknown",
                                "eventType", "custom.experimental.event",
                                "payload", Map.of("knowledge_point", "DROP")
                        )
                )
        );

        List<Object> events = listValue(requestBody.get().get("events"));
        assertThat(events).hasSize(2);
        assertThat(events)
                .extracting(event -> mapValue(event).get("event_type"))
                .containsExactly(
                        Contracts.LearningEventTypes.EVIDENCE_USED,
                        Contracts.LearningEventTypes.PRACTICE_ATTEMPT_SUBMITTED
                );
        assertThat(events)
                .extracting(event -> mapValue(event).get("id"))
                .containsExactly("legacy-qa", "legacy-practice");
    }

    private List<Map<String, Object>> rawLearningEvents() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("knowledge_point", "Queue");

        Map<String, Object> event = new LinkedHashMap<>();
        event.put("eventType", "mastery.updated");
        event.put("userId", "user-1");
        event.put("subjectId", "data-structure");
        event.put("conceptId", "queue");
        event.put("hashKey", "hash-1");
        event.put("payload", payload);

        Map<String, Object> nextStepPayload = new LinkedHashMap<>();
        nextStepPayload.put("recommendation", "Review queue amortized complexity");
        Map<String, Object> nextStepEvent = new LinkedHashMap<>();
        nextStepEvent.put("id", "event-2");
        nextStepEvent.put("eventType", "next.step.recommended");
        nextStepEvent.put("userId", "user-1");
        nextStepEvent.put("payload", nextStepPayload);
        return List.of(event, nextStepEvent);
    }

    private ChatAsyncJob chatJob(String jobId, String userId, String sessionId, String subjectId) {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        return new ChatAsyncJob(
                jobId,
                userId,
                sessionId,
                sessionId,
                "client-1",
                "request-1",
                "trace-1",
                ChatJobStatus.PENDING,
                Map.of("subject_id", subjectId),
                "",
                "",
                "",
                "qa",
                null,
                null,
                now.plusSeconds(300),
                now,
                now
        );
    }

    private ChatAsyncJob legacyChatJobWithoutSubject(String jobId, String userId, String sessionId) {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        return new ChatAsyncJob(
                jobId,
                userId,
                sessionId,
                sessionId,
                "client-1",
                "request-1",
                "trace-1",
                ChatJobStatus.PENDING,
                Map.of("route", "qa"),
                "",
                "",
                "",
                "qa",
                null,
                null,
                now.plusSeconds(300),
                now,
                now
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
