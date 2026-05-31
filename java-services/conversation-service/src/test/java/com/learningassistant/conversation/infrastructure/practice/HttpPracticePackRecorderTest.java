package com.learningassistant.conversation.infrastructure.practice;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.GeneratedPracticePackRequest;
import com.learningassistant.contracts.generated.Contracts.InternalPracticePackResponse;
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

class HttpPracticePackRecorderTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void postsGeneratedPracticePackUsingGeneratedContractPayload() throws IOException {
        AtomicReference<String> requestMethod = new AtomicReference<>("");
        AtomicReference<String> authenticatedUser = new AtomicReference<>("");
        AtomicReference<Map<String, Object>> requestBody = new AtomicReference<>(Map.of());
        Contracts.ApiRequest apiRequest = Contracts.buildRequest(
                Contracts.InternalApiOperations.PERSIST_GENERATED_PRACTICE_PACK
        );
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(apiRequest.path(), exchange -> {
            requestMethod.set(exchange.getRequestMethod());
            authenticatedUser.set(exchange.getRequestHeaders().getFirst("X-Authenticated-User-ID"));
            requestBody.set(objectMapper.readValue(
                    exchange.getRequestBody().readAllBytes(),
                    new TypeReference<Map<String, Object>>() {}
            ));
            byte[] body = objectMapper.writeValueAsBytes(Map.of(
                    "subject_id", "algorithms",
                    "items", List.of(Map.of("id", "q1")),
                    "quiz_request", Map.of("topic", "binary tree"),
                    "generation_status", Map.of("status", "degraded"),
                    "errors", List.of(),
                    "message", "Generated practice pack."
            ));
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        var recorder = new HttpPracticePackRecorder(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                800,
                HttpClient.newHttpClient(),
                objectMapper,
                Runnable::run
        );

        recorder.recordGeneratedPack(chatJob(), aiTaskResult());

        assertThat(requestMethod).hasValue(apiRequest.method());
        assertThat(authenticatedUser).hasValue("user-1");
        assertThat(requestBody.get())
                .containsEntry("user_id", "user-1")
                .containsEntry("session_id", "session-1")
                .containsEntry("subject_id", "algorithms")
                .containsEntry("request_text", "Generate binary tree practice")
                .containsEntry("client_request_id", "ai-task:task-123")
                .containsEntry("message", "Generated practice pack.")
                .doesNotContainKeys("userId", "sessionId", "subjectId", "requestText", "clientRequestId");
        Map<String, Object> quizRequest = mapValue(requestBody.get().get("quiz_request"));
        List<?> items = (List<?>) requestBody.get().get("items");
        Map<String, Object> item = mapValue(items.getFirst());
        Map<String, Object> generationStatus = mapValue(requestBody.get().get("generation_status"));
        assertThat(quizRequest).containsEntry("topic", "binary tree");
        assertThat(items).hasSize(1);
        assertThat(item).containsEntry("id", "q1");
        assertThat(generationStatus)
                .containsEntry("status", "degraded")
                .containsEntry("quality_bucket", "silver")
                .containsEntry("ai_task_id", "task-123")
                .containsEntry("conversation_job_id", "job-123")
                .containsEntry("source", Contracts.AiTaskChannels.PRACTICE_GENERATE_RESULT.routingKey());
        assertThat(mapValue(generationStatus.get("tool_invocation_trace")))
                .containsEntry("runtime", "QuestionGenerationGraph");
    }

    @Test
    void postsGeneratedPracticePackWithFinalResponseToolInvocationTraceFallback() throws IOException {
        AtomicReference<Map<String, Object>> requestBody = new AtomicReference<>(Map.of());
        Contracts.ApiRequest apiRequest = Contracts.buildRequest(
                Contracts.InternalApiOperations.PERSIST_GENERATED_PRACTICE_PACK
        );
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(apiRequest.path(), exchange -> {
            requestBody.set(objectMapper.readValue(
                    exchange.getRequestBody().readAllBytes(),
                    new TypeReference<Map<String, Object>>() {}
            ));
            byte[] body = objectMapper.writeValueAsBytes(Map.of(
                    "subject_id", "algorithms",
                    "items", List.of(Map.of("id", "q1")),
                    "quiz_request", Map.of("topic", "binary tree"),
                    "generation_status", Map.of("status", "completed"),
                    "errors", List.of(),
                    "message", "Generated practice pack."
            ));
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        var recorder = new HttpPracticePackRecorder(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                800,
                HttpClient.newHttpClient(),
                objectMapper,
                Runnable::run
        );

        recorder.recordGeneratedPack(chatJob(), aiTaskResult(
                Map.of(),
                Map.of("toolCallCount", "2", "didUseWebSearch", "false")
        ));

        Map<String, Object> generationStatus = mapValue(requestBody.get().get("generation_status"));
        assertThat(mapValue(generationStatus.get("tool_invocation_trace")))
                .containsEntry("toolCallCount", "2")
                .containsEntry("didUseWebSearch", "false");
    }

    @Test
    void validatesGeneratedInternalPracticePackResponseContract() {
        var recorder = new HttpPracticePackRecorder(
                "http://127.0.0.1:1",
                800,
                HttpClient.newHttpClient(),
                objectMapper,
                Runnable::run
        );
        GeneratedPracticePackRequest request = new GeneratedPracticePackRequest(
                "ai-task:task-123",
                List.of(),
                generationStatus(Contracts.PracticeGenerationStatuses.COMPLETED),
                List.of(internalQuizItem("q1")),
                "Generated practice pack.",
                internalQuizRequest(Map.of()),
                "Generate binary tree practice",
                "session-1",
                "algorithms",
                "user-1"
        );
        Contracts.ApiRequest apiRequest = Contracts.buildRequest(Contracts.InternalApiOperations.PERSIST_GENERATED_PRACTICE_PACK);

        assertThat(apiRequest.successStatuses()).containsExactly(200);
        assertThat(request.generationStatus().status()).isEqualTo(Contracts.PracticeGenerationStatuses.COMPLETED);
        assertThat(recorder.accepted(apiRequest, 200, request, new InternalPracticePackResponse(
                List.of(),
                generationStatus(Contracts.PracticeGenerationStatuses.COMPLETED),
                List.of(internalQuizItem("q1")),
                "Generated practice pack.",
                null,
                internalQuizRequest(Map.of("topic", "binary tree")),
                "algorithms"
        ))).isTrue();
        assertThat(recorder.accepted(apiRequest, 202, request, new InternalPracticePackResponse(
                List.of(),
                generationStatus(Contracts.PracticeGenerationStatuses.COMPLETED),
                List.of(internalQuizItem("q1")),
                "Generated practice pack.",
                null,
                internalQuizRequest(Map.of("topic", "binary tree")),
                "algorithms"
        ))).isFalse();
        assertThat(recorder.accepted(apiRequest, 200, request, new InternalPracticePackResponse(
                List.of(),
                generationStatus(Contracts.PracticeGenerationStatuses.COMPLETED),
                List.of(internalQuizItem("q1")),
                "Generated practice pack.",
                null,
                internalQuizRequest(Map.of()),
                "other-subject"
        ))).isFalse();
        assertThat(recorder.accepted(apiRequest, 200, request, new InternalPracticePackResponse(
                List.of(),
                generationStatus(Contracts.PracticeGenerationStatuses.COMPLETED),
                null,
                "Generated practice pack.",
                null,
                internalQuizRequest(Map.of()),
                "algorithms"
        ))).isFalse();
        assertThat(recorder.accepted(apiRequest, 200, request, new InternalPracticePackResponse(
                List.of(),
                generationStatus(Contracts.PracticeGenerationStatuses.COMPLETED),
                List.of(),
                "Generated practice pack.",
                null,
                internalQuizRequest(Map.of()),
                "algorithms"
        ))).isFalse();
        assertThat(recorder.accepted(apiRequest, 200, request, new InternalPracticePackResponse(
                List.of(),
                generationStatus(Contracts.PracticeGenerationStatuses.DEGRADED),
                List.of(internalQuizItem("q1")),
                "Generated practice pack.",
                null,
                internalQuizRequest(Map.of()),
                "algorithms"
        ))).isFalse();
        assertThat(recorder.accepted(apiRequest, 200, request, new InternalPracticePackResponse(
                List.of(),
                generationStatus("queued"),
                List.of(internalQuizItem("q1")),
                "Generated practice pack.",
                null,
                internalQuizRequest(Map.of()),
                "algorithms"
        ))).isFalse();
        assertThat(recorder.accepted(apiRequest, 200, request, null)).isFalse();
    }

    private Contracts.InternalQuizItem internalQuizItem(String id) {
        return objectMapper.convertValue(Map.of("id", id), Contracts.InternalQuizItem.class);
    }

    private Contracts.InternalQuizRequestResolution internalQuizRequest(Map<String, Object> value) {
        return objectMapper.convertValue(value, Contracts.InternalQuizRequestResolution.class);
    }

    private Contracts.InternalPracticeGenerationStatus generationStatus(String status) {
        return new Contracts.InternalPracticeGenerationStatus(
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                Map.of(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                status,
                Map.of()
        );
    }

    private ChatAsyncJob chatJob() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        Map<String, Object> requestPayload = new LinkedHashMap<>();
        requestPayload.put("subject_id", "algorithms");
        requestPayload.put("question", "Generate binary tree practice");
        return new ChatAsyncJob(
                "job-123",
                "user-1",
                "session-1",
                "session-1",
                "client-1",
                "request-1",
                "trace-1",
                ChatJobStatus.PENDING,
                requestPayload,
                "",
                "",
                "",
                "practice_generation",
                null,
                null,
                now.plusSeconds(300),
                now,
                now
        );
    }

    private Contracts.AiTaskResult aiTaskResult() {
        return aiTaskResult(Map.of("runtime", "QuestionGenerationGraph"), Map.of());
    }

    private Contracts.AiTaskResult aiTaskResult(
            Map<String, Object> topLevelTrace,
            Map<String, Object> finalResponseTrace
    ) {
        Map<String, Object> quizRequest = new LinkedHashMap<>();
        quizRequest.put("topic", "binary tree");
        quizRequest.put("count", 1);

        Map<String, Object> finalResponse = new LinkedHashMap<>();
        finalResponse.put("quiz_request", quizRequest);
        finalResponse.put("final_answer", "Generated practice pack.");
        finalResponse.put("generation_status", Map.of(
                "status", Contracts.PracticeGenerationStatuses.DEGRADED,
                "degraded_reason", "partial_context",
                "quality_bucket", "silver"
        ));
        if (finalResponseTrace != null && !finalResponseTrace.isEmpty()) {
            finalResponse.put("tool_invocation_trace", finalResponseTrace);
        }

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", "q1");
        item.put("question", "Which traversal visits the root before child nodes?");
        item.put("answer", "preorder");
        item.put("correct_option", "A");
        item.put("options", List.of(
                Map.of("key", "A", "text", "Preorder"),
                Map.of("key", "B", "text", "Inorder"),
                Map.of("key", "C", "text", "Postorder"),
                Map.of("key", "D", "text", "Level order")
        ));

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("runtime", "QuestionGenerationGraph");
        metrics.put("elapsed_ms", 42);

        return new Contracts.AiTaskResult(
                null,
                List.of(),
                Map.of(),
                finalResponse,
                List.of(),
                metrics,
                List.of(objectMapper.convertValue(item, Contracts.AiQuizItem.class)),
                "completed",
                "task-123",
                topLevelTrace
        );
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> mapValue(Object value) {
        return (Map<String, Object>) value;
    }
}
