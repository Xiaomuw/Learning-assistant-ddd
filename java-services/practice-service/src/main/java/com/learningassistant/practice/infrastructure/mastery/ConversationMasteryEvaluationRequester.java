package com.learningassistant.practice.infrastructure.mastery;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.InternalAiJobResponse;
import com.learningassistant.contracts.generated.Contracts.MasteryEvaluationRequest;
import com.learningassistant.practice.application.MasteryEvaluationRequester;
import com.learningassistant.practice.domain.PracticeAttempt;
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
public class ConversationMasteryEvaluationRequester implements MasteryEvaluationRequester {
    private static final Logger LOGGER = LoggerFactory.getLogger(ConversationMasteryEvaluationRequester.class);
    private static final String PRACTICE_ATTEMPT_SUBMITTED_EVENT_TYPE = Contracts.LearningEventTypes.PRACTICE_ATTEMPT_SUBMITTED;

    private final String conversationServiceUrl;
    private final long timeoutMs;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final Executor executor;

    public ConversationMasteryEvaluationRequester(
            @Value("${practice.conversation-service-url:http://localhost:8103}") String conversationServiceUrl,
            @Value("${practice.mastery-evaluation-timeout-ms:1500}") long timeoutMs,
            HttpClient httpClient,
            ObjectMapper objectMapper,
            @Qualifier("practiceLearningEventExecutor") Executor executor
    ) {
        this.conversationServiceUrl = trimTrailingSlash(conversationServiceUrl);
        this.timeoutMs = Math.max(250, timeoutMs);
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
        this.executor = executor;
    }

    @Override
    public void requestPracticeAttemptEvaluation(PracticeAttempt attempt) {
        try {
            CompletableFuture.runAsync(() -> postMasteryEvaluation(attempt), executor)
                    .exceptionally(exc -> {
                        LOGGER.warn("failed to request mastery evaluation for attempt {}", attempt.id(), exc);
                        return null;
                    });
        } catch (RuntimeException exc) {
            LOGGER.warn("failed to enqueue mastery evaluation request for attempt {}", attempt.id(), exc);
        }
    }

    private void postMasteryEvaluation(PracticeAttempt attempt) {
        try {
            Contracts.ApiOperation operation = Contracts.InternalApiOperations.START_MASTERY_EVALUATION;
            Contracts.ApiRequest apiRequest = Contracts.buildRequest(
                    operation,
                    Map.of(),
                    Map.of(),
                    requestPayload(attempt)
            );
            String body = objectMapper.writeValueAsString(apiRequest.body());
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(conversationServiceUrl + apiRequest.path()))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("Content-Type", "application/json")
                    .method(apiRequest.method(), HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (!Contracts.isExpectedSuccessStatus(apiRequest, response.statusCode())) {
                LOGGER.warn("conversation-service rejected mastery evaluation request for attempt {} with status {}", attempt.id(), response.statusCode());
                return;
            }
            InternalAiJobResponse accepted = objectMapper.readValue(response.body(), InternalAiJobResponse.class);
            if (!accepted(apiRequest, response.statusCode(), accepted)) {
                LOGGER.warn("conversation-service returned invalid mastery evaluation response for attempt {}: {}", attempt.id(), response.body());
            }
        } catch (JsonProcessingException exc) {
            LOGGER.warn("failed to serialize or parse mastery evaluation request for attempt {}", attempt.id(), exc);
        } catch (Exception exc) {
            LOGGER.warn("failed to post mastery evaluation request for attempt {}", attempt.id(), exc);
        }
    }

    boolean accepted(Contracts.ApiRequest apiRequest, int statusCode, InternalAiJobResponse response) {
        if (!Contracts.isExpectedSuccessStatus(apiRequest, statusCode)) {
            return false;
        }
        if (response == null
                || textValue(response.jobId()).isBlank()
                || textValue(response.requestId()).isBlank()
                || response.retryable() == null
                || response.retryAfterMs() == null
                || response.retryAfterMs() < 0) {
            return false;
        }
        String status = textValue(response.status());
        boolean hasError = response.error() != null && !response.error().isEmpty();
        boolean pendingAck = Contracts.InternalAiJobResponseStatuses.PENDING.equals(status)
                && response.retryable()
                && response.response() == null
                && !hasError;
        boolean completedAck = Contracts.InternalAiJobResponseStatuses.COMPLETED.equals(status)
                && !response.retryable()
                && !hasError
                && response.response() != null
                && !response.response().isEmpty();
        return pendingAck || completedAck;
    }

    private MasteryEvaluationRequest requestPayload(PracticeAttempt attempt) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("attempt", attemptPayload(attempt));
        payload.put("attempt_payloads", List.of(attemptPayload(attempt)));
        payload.put("learning_events", List.of(learningEvent(attempt)));
        payload.put("consumed_signal_ids", List.of(attempt.id()));

        return new MasteryEvaluationRequest(
                "practice-attempt:" + attempt.idempotencyKey(),
                null,
                payload,
                "根据最新练习提交评估掌握度",
                attempt.sessionId(),
                attempt.subjectId(),
                attempt.userId()
        );
    }

    private Map<String, Object> attemptPayload(PracticeAttempt attempt) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("attempt_id", attempt.id());
        payload.put("user_id", attempt.userId());
        payload.put("session_id", attempt.sessionId());
        payload.put("subject_id", attempt.subjectId());
        payload.put("question_id", attempt.questionId());
        payload.put("question", textValue(attempt.questionSnapshot().get("question")));
        payload.put("knowledge_point", knowledgePoint(attempt.questionSnapshot()));
        payload.put("concept_id", firstText(
                attempt.questionSnapshot().get("concept_id"),
                attempt.questionSnapshot().get("knowledge_point"),
                attempt.questionId()
        ));
        payload.put("selected_option", attempt.selectedOption());
        payload.put("correct_option", attempt.correctOption());
        payload.put("is_correct", attempt.correct());
        payload.put("score", attempt.correct() ? 1.0 : 0.0);
        payload.put("question_snapshot", attempt.questionSnapshot());
        return payload;
    }

    private Map<String, Object> learningEvent(PracticeAttempt attempt) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("id", attempt.id());
        event.put("event_type", PRACTICE_ATTEMPT_SUBMITTED_EVENT_TYPE);
        event.put("user_id", attempt.userId());
        event.put("subject_id", attempt.subjectId());
        event.put("concept_id", firstText(
                attempt.questionSnapshot().get("concept_id"),
                attempt.questionSnapshot().get("knowledge_point"),
                attempt.questionId()
        ));
        event.put("graph_run_id", "");
        event.put("hash_key", "practice_attempt:" + attempt.idempotencyKey());
        event.put("payload", attemptPayload(attempt));
        return event;
    }

    private String knowledgePoint(Map<String, Object> questionSnapshot) {
        String value = textValue(questionSnapshot.get("knowledge_point"));
        return value.isBlank() ? "待复习知识点" : value;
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

    private String trimTrailingSlash(String url) {
        String normalized = textValue(url);
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized.isBlank() ? "http://localhost:8103" : normalized;
    }
}
