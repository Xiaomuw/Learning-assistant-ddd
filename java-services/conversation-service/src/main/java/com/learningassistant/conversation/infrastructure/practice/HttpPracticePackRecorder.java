package com.learningassistant.conversation.infrastructure.practice;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.GeneratedPracticePackRequest;
import com.learningassistant.contracts.generated.Contracts.InternalPracticePackResponse;
import com.learningassistant.conversation.application.PracticePackRecorder;
import com.learningassistant.conversation.domain.ChatAsyncJob;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class HttpPracticePackRecorder implements PracticePackRecorder {
    private static final Logger LOGGER = LoggerFactory.getLogger(HttpPracticePackRecorder.class);

    private final String practiceServiceUrl;
    private final long timeoutMs;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final Executor executor;

    public HttpPracticePackRecorder(
            @Value("${learning.practice.service-url:http://localhost:8104}") String practiceServiceUrl,
            @Value("${learning.practice.generated-pack-timeout-ms:1500}") long timeoutMs,
            @Qualifier("conversationPracticeHttpClient") HttpClient httpClient,
            ObjectMapper objectMapper,
            @Qualifier("conversationPracticePackExecutor") Executor executor
    ) {
        this.practiceServiceUrl = trimTrailingSlash(practiceServiceUrl);
        this.timeoutMs = Math.max(250, timeoutMs);
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
        this.executor = executor;
    }

    @Override
    public void recordGeneratedPack(ChatAsyncJob job, Contracts.AiTaskResult result) {
        if (job == null || result == null || !completed(result) || result.quizItems() == null || result.quizItems().isEmpty()) {
            return;
        }
        GeneratedPracticePackRequest payload = payload(job, result);
        try {
            CompletableFuture.runAsync(() -> postGeneratedPack(job.jobId(), job.userId(), payload), executor)
                    .exceptionally(exc -> {
                        LOGGER.warn("failed to persist generated practice pack for task {}", job.jobId(), exc);
                        return null;
                    });
        } catch (RuntimeException exc) {
            LOGGER.warn("failed to enqueue generated practice pack persistence for task {}", job.jobId(), exc);
        }
    }

    private void postGeneratedPack(String taskId, String userId, GeneratedPracticePackRequest payload) {
        try {
            Contracts.ApiOperation operation = Contracts.InternalApiOperations.PERSIST_GENERATED_PRACTICE_PACK;
            Contracts.ApiRequest apiRequest = Contracts.buildRequest(
                    operation,
                    Map.of(),
                    Map.of(),
                    payload
            );
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(practiceServiceUrl + apiRequest.path()))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("Content-Type", "application/json")
                    .header("X-Authenticated-User-ID", userId)
                    .method(apiRequest.method(), HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(apiRequest.body())))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (!Contracts.isExpectedSuccessStatus(apiRequest, response.statusCode())) {
                LOGGER.warn("practice-service rejected generated practice pack for task {} with status {}", taskId, response.statusCode());
                return;
            }
            InternalPracticePackResponse accepted = objectMapper.readValue(response.body(), InternalPracticePackResponse.class);
            if (!accepted(apiRequest, response.statusCode(), payload, accepted)) {
                LOGGER.warn("practice-service returned invalid generated practice pack response for task {}: {}", taskId, response.body());
            }
        } catch (JsonProcessingException exc) {
            LOGGER.warn("failed to serialize or parse generated practice pack for task {}", taskId, exc);
        } catch (Exception exc) {
            LOGGER.warn("failed to post generated practice pack for task {}", taskId, exc);
        }
    }

    boolean accepted(Contracts.ApiRequest apiRequest, int statusCode, GeneratedPracticePackRequest request, InternalPracticePackResponse response) {
        if (!Contracts.isExpectedSuccessStatus(apiRequest, statusCode)) {
            return false;
        }
        if (request == null
                || response == null
                || request.items() == null
                || request.items().isEmpty()
                || response.items() == null
                || response.items().size() != request.items().size()
                || textValue(response.subjectId()).isBlank()) {
            return false;
        }
        String requestStatus = generationStatus(request.generationStatus());
        String responseStatus = generationStatus(response.generationStatus());
        if (!Contracts.PracticeGenerationStatuses.ALL.contains(responseStatus)) {
            return false;
        }
        if (!requestStatus.isBlank() && !requestStatus.equals(responseStatus)) {
            return false;
        }
        String requestSubjectId = textValue(request.subjectId());
        return requestSubjectId.isBlank() || requestSubjectId.equals(textValue(response.subjectId()));
    }

    @SuppressWarnings("unchecked")
    private GeneratedPracticePackRequest payload(ChatAsyncJob job, Contracts.AiTaskResult result) {
        Map<String, Object> requestPayload = job.requestPayload() == null ? Map.of() : job.requestPayload();
        Map<String, Object> finalResponse = result.finalResponse() == null ? Map.of() : result.finalResponse();
        Map<String, Object> metrics = result.metrics() == null ? Map.of() : result.metrics();
        Map<String, Object> quizRequest = finalResponse.get("quiz_request") instanceof Map<?, ?>
                ? new LinkedHashMap<>((Map<String, Object>) finalResponse.get("quiz_request"))
                : defaultQuizRequest(job, requestPayload, result.quizItems().size());
        Map<String, Object> generationStatus = finalResponse.get("generation_status") instanceof Map<?, ?>
                ? new LinkedHashMap<>((Map<String, Object>) finalResponse.get("generation_status"))
                : new LinkedHashMap<>();
        if (generationStatus(generationStatus).isBlank()) {
            generationStatus.put("status", Contracts.PracticeGenerationStatuses.COMPLETED);
        }
        generationStatus.putIfAbsent("runtime", textValue(metrics.getOrDefault("runtime", finalResponse.getOrDefault("runtime", "QuestionGenerationGraph"))));
        generationStatus.put("ai_task_id", result.taskId());
        generationStatus.put("conversation_job_id", job.jobId());
        generationStatus.put("source", Contracts.AiTaskChannels.PRACTICE_GENERATE_RESULT.routingKey());
        generationStatus.put("metrics", metrics);
        generationStatus.put("tool_invocation_trace", toolInvocationTrace(result, finalResponse));

        String subjectId = firstText(requestPayload.get("subject_id"), requestPayload.get("notebook_id"), "data-structure");
        String requestText = firstText(requestPayload.get("question"), job.finalAnswer(), "AI 练习题包");
        String message = firstText(finalResponse.get("final_answer"), finalResponse.get("answer"), "AI Worker 已生成练习题包。");
        return new GeneratedPracticePackRequest(
                "ai-task:" + result.taskId(),
                List.of(),
                objectMapper.convertValue(generationStatus, Contracts.InternalPracticeGenerationStatus.class),
                internalQuizItems(result.quizItems()),
                message,
                objectMapper.convertValue(quizRequest, Contracts.InternalQuizRequestResolution.class),
                requestText,
                job.sessionId(),
                subjectId,
                job.userId()
        );
    }

    private List<Contracts.InternalQuizItem> internalQuizItems(List<Contracts.AiQuizItem> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        return values.stream()
                .filter(item -> item != null)
                .map(item -> objectMapper.convertValue(item, Contracts.InternalQuizItem.class))
                .toList();
    }

    private String generationStatus(Map<String, Object> generationStatus) {
        return generationStatus == null ? "" : textValue(generationStatus.get("status"));
    }

    private String generationStatus(Contracts.InternalPracticeGenerationStatus generationStatus) {
        return generationStatus == null ? "" : textValue(generationStatus.status());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> toolInvocationTrace(Contracts.AiTaskResult result, Map<String, Object> finalResponse) {
        if (result.toolInvocationTrace() != null && !result.toolInvocationTrace().isEmpty()) {
            return result.toolInvocationTrace();
        }
        Object trace = finalResponse == null ? null : finalResponse.get("tool_invocation_trace");
        if (trace instanceof Map<?, ?>) {
            return new LinkedHashMap<>((Map<String, Object>) trace);
        }
        return Map.of();
    }

    private boolean completed(Contracts.AiTaskResult result) {
        return Contracts.AiTaskResultStatuses.COMPLETED.equals(result.status());
    }

    private Map<String, Object> defaultQuizRequest(ChatAsyncJob job, Map<String, Object> requestPayload, int count) {
        Map<String, Object> quizRequest = new LinkedHashMap<>();
        quizRequest.put("is_quiz_request", true);
        quizRequest.put("action", Contracts.QuizRequestActions.GENERATE_PRACTICE_PACK);
        quizRequest.put("intent", Contracts.QuizRequestIntents.QUIZ_GENERATION);
        quizRequest.put("topic", firstText(requestPayload.get("question"), "AI 练习题包"));
        quizRequest.put("subject_id", firstText(requestPayload.get("subject_id"), requestPayload.get("notebook_id"), "data-structure"));
        quizRequest.put("source", Contracts.QuizRequestSources.EXPLICIT_USER_INPUT);
        quizRequest.put("question_type", Contracts.QuizQuestionTypes.SINGLE_CHOICE);
        quizRequest.put("difficulty", Contracts.QuizDifficulties.ADAPTIVE);
        quizRequest.put("count", count);
        quizRequest.put("target_module", Contracts.QuizTargetModules.PRACTICE);
        quizRequest.put("conversation_job_id", job.jobId());
        return quizRequest;
    }

    private String trimTrailingSlash(String url) {
        String normalized = firstText(url);
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized.isBlank() ? "http://localhost:8104" : normalized;
    }

    private String firstText(Object... values) {
        for (Object value : values) {
            String text = textValue(value);
            if (!text.isBlank()) {
                return text;
            }
        }
        return "";
    }

    private String textValue(Object value) {
        return String.valueOf(value == null ? "" : value).trim();
    }
}
