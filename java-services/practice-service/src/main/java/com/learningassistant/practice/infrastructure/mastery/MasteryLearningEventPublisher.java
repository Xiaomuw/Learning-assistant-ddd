package com.learningassistant.practice.infrastructure.mastery;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.AppendLearningEventsResponse;
import com.learningassistant.contracts.generated.Contracts.LearningEvent;
import com.learningassistant.contracts.generated.Contracts.LearningEventsRequest;
import com.learningassistant.practice.application.LearningEventPublisher;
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
public class MasteryLearningEventPublisher implements LearningEventPublisher {
    private static final Logger LOGGER = LoggerFactory.getLogger(MasteryLearningEventPublisher.class);
    private static final String PRACTICE_ATTEMPT_SUBMITTED_EVENT_TYPE = Contracts.LearningEventTypes.PRACTICE_ATTEMPT_SUBMITTED;

    private final String masteryServiceUrl;
    private final long timeoutMs;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final Executor executor;

    public MasteryLearningEventPublisher(
            @Value("${practice.mastery-service-url:http://localhost:8105}") String masteryServiceUrl,
            @Value("${practice.learning-event-timeout-ms:1500}") long timeoutMs,
            HttpClient httpClient,
            ObjectMapper objectMapper,
            @Qualifier("practiceLearningEventExecutor") Executor executor
    ) {
        this.masteryServiceUrl = trimTrailingSlash(masteryServiceUrl);
        this.timeoutMs = Math.max(250, timeoutMs);
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
        this.executor = executor;
    }

    @Override
    public void publishPracticeAttempt(PracticeAttempt attempt) {
        try {
            CompletableFuture.runAsync(() -> postAttemptEvent(attempt), executor)
                    .exceptionally(exc -> {
                        LOGGER.warn("failed to publish practice learning event for attempt {}", attempt.id(), exc);
                        return null;
                    });
        } catch (RuntimeException exc) {
            LOGGER.warn("failed to enqueue practice learning event for attempt {}", attempt.id(), exc);
        }
    }

    private void postAttemptEvent(PracticeAttempt attempt) {
        try {
            Contracts.ApiOperation operation = Contracts.InternalApiOperations.APPEND_LEARNING_EVENTS;
            LearningEventsRequest payload = new LearningEventsRequest(List.of(eventPayload(attempt)));
            Contracts.ApiRequest apiRequest = Contracts.buildRequest(
                    operation,
                    Map.of(),
                    Map.of(),
                    payload
            );
            String body = objectMapper.writeValueAsString(apiRequest.body());
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(masteryServiceUrl + apiRequest.path()))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("Content-Type", "application/json")
                    .method(apiRequest.method(), HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (!Contracts.isExpectedSuccessStatus(apiRequest, response.statusCode())) {
                LOGGER.warn("mastery-service returned non-contract status {} for practice learning event on attempt {}", response.statusCode(), attempt.id());
                return;
            }
            AppendLearningEventsResponse accepted = objectMapper.readValue(response.body(), AppendLearningEventsResponse.class);
            if (!accepted(apiRequest, response.statusCode(), 1, accepted)) {
                LOGGER.warn("mastery-service returned invalid append learning events response for attempt {}: {}", attempt.id(), response.body());
            }
        } catch (JsonProcessingException exc) {
            LOGGER.warn("failed to serialize or parse practice learning event for attempt {}", attempt.id(), exc);
        } catch (Exception exc) {
            LOGGER.warn("failed to post practice learning event for attempt {}", attempt.id(), exc);
        }
    }

    boolean accepted(Contracts.ApiRequest apiRequest, int statusCode, int requestedEvents, AppendLearningEventsResponse response) {
        if (!Contracts.isExpectedSuccessStatus(apiRequest, statusCode)) {
            return false;
        }
        if (response == null || response.accepted() == null || response.inserted() == null || response.duplicates() == null) {
            return false;
        }
        return response.accepted() >= 0
                && response.inserted() >= 0
                && response.duplicates() >= 0
                && response.accepted().equals(response.inserted() + response.duplicates())
                && response.accepted().equals(Math.max(0, requestedEvents));
    }

    private LearningEvent eventPayload(PracticeAttempt attempt) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("subject_id", attempt.subjectId());
        payload.put("session_id", attempt.sessionId());
        payload.put("question_id", attempt.questionId());
        payload.put("knowledge_point", knowledgePoint(attempt.questionSnapshot()));
        payload.put("chapter_id", textValue(attempt.questionSnapshot().get("chapter_id")));
        payload.put("topic_id", textValue(attempt.questionSnapshot().get("topic_id")));
        payload.put("concept_id", textValue(attempt.questionSnapshot().get("concept_id")));
        payload.put("concept_name", textValue(attempt.questionSnapshot().get("concept_name")));
        payload.put("selected_option", attempt.selectedOption());
        payload.put("correct_option", attempt.correctOption());
        payload.put("is_correct", attempt.correct());
        if (!attempt.correct()) {
            payload.put("weak_points", List.of(knowledgePoint(attempt.questionSnapshot())));
        }

        return new LearningEvent(
                textValue(payload.get("concept_id")),
                PRACTICE_ATTEMPT_SUBMITTED_EVENT_TYPE,
                "",
                "practice_attempt:" + attempt.idempotencyKey(),
                attempt.id(),
                payload,
                attempt.subjectId(),
                attempt.userId()
        );
    }

    private String knowledgePoint(Map<String, Object> questionSnapshot) {
        String value = textValue(questionSnapshot.get("knowledge_point"));
        return value.isBlank() ? "待复习知识点" : value;
    }

    private String textValue(Object value) {
        return String.valueOf(value == null ? "" : value).trim();
    }

    private String trimTrailingSlash(String url) {
        String normalized = textValue(url);
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized.isBlank() ? "http://localhost:8105" : normalized;
    }
}
