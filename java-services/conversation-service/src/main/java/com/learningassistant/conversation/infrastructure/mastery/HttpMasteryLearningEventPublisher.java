package com.learningassistant.conversation.infrastructure.mastery;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.AppendLearningEventsResponse;
import com.learningassistant.contracts.generated.Contracts.LearningEvent;
import com.learningassistant.contracts.generated.Contracts.LearningEventsRequest;
import com.learningassistant.conversation.application.MasteryLearningEventPublisher;
import com.learningassistant.conversation.domain.ChatAsyncJob;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class HttpMasteryLearningEventPublisher implements MasteryLearningEventPublisher {
    private static final Logger LOGGER = LoggerFactory.getLogger(HttpMasteryLearningEventPublisher.class);
    private static final String DEFAULT_NOTEBOOK_ID = "data-structure";
    private static final Map<String, String> LEARNING_EVENT_TYPE_ALIASES = Map.of(
            "practice_attempt", Contracts.LearningEventTypes.PRACTICE_ATTEMPT_SUBMITTED,
            "practice_attempted", Contracts.LearningEventTypes.PRACTICE_ATTEMPT_SUBMITTED,
            "qa_answered", Contracts.LearningEventTypes.QUESTION_ANSWERED,
            "qa_exposure", Contracts.LearningEventTypes.EVIDENCE_USED
    );

    private final String masteryServiceUrl;
    private final long timeoutMs;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final Executor executor;

    public HttpMasteryLearningEventPublisher(
            @Value("${learning.mastery.service-url:http://localhost:8105}") String masteryServiceUrl,
            @Value("${learning.mastery.learning-event-timeout-ms:1500}") long timeoutMs,
            @Qualifier("conversationMasteryHttpClient") HttpClient httpClient,
            ObjectMapper objectMapper,
            @Qualifier("conversationMasteryLearningEventExecutor") Executor executor
    ) {
        this.masteryServiceUrl = trimTrailingSlash(masteryServiceUrl);
        this.timeoutMs = Math.max(250, timeoutMs);
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
        this.executor = executor;
    }

    @Override
    public void publishLearningEvents(ChatAsyncJob job, List<Map<String, Object>> learningEvents) {
        String taskId = job == null ? "" : firstText(job.jobId());
        if (taskId.isBlank()) {
            return;
        }
        List<Map<String, Object>> normalizedEvents = normalizeEvents(job, learningEvents);
        if (normalizedEvents.isEmpty()) {
            return;
        }
        try {
            CompletableFuture.runAsync(() -> postEvents(taskId, normalizedEvents), executor)
                    .exceptionally(exc -> {
                        LOGGER.warn("failed to publish mastery learning events for task {}", taskId, exc);
                        return null;
                    });
        } catch (RuntimeException exc) {
            LOGGER.warn("failed to enqueue mastery learning events for task {}", taskId, exc);
        }
    }

    private void postEvents(String taskId, List<Map<String, Object>> events) {
        try {
            Contracts.ApiOperation operation = Contracts.InternalApiOperations.APPEND_LEARNING_EVENTS;
            LearningEventsRequest payload = new LearningEventsRequest(events.stream().map(this::contractEvent).toList());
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
                LOGGER.warn("mastery-service returned non-contract status {} for {} learning events on task {}", response.statusCode(), events.size(), taskId);
                return;
            }
            AppendLearningEventsResponse accepted = objectMapper.readValue(response.body(), AppendLearningEventsResponse.class);
            if (!accepted(apiRequest, response.statusCode(), events.size(), accepted)) {
                LOGGER.warn("mastery-service returned invalid append learning events response for task {}: {}", taskId, response.body());
            }
        } catch (JsonProcessingException exc) {
            LOGGER.warn("failed to serialize or parse mastery learning events for task {}", taskId, exc);
        } catch (Exception exc) {
            LOGGER.warn("failed to post mastery learning events for task {}", taskId, exc);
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

    @SuppressWarnings("unchecked")
    private LearningEvent contractEvent(Map<String, Object> event) {
        Map<String, Object> payload = event.get("payload") instanceof Map<?, ?>
                ? new LinkedHashMap<>((Map<String, Object>) event.get("payload"))
                : Map.of();
        return new LearningEvent(
                firstText(event.get("concept_id"), event.get("conceptId")),
                firstText(event.get("event_type"), event.get("eventType")),
                firstText(event.get("graph_run_id"), event.get("graphRunId")),
                firstText(event.get("hash_key"), event.get("hashKey")),
                firstText(event.get("id")),
                payload,
                firstText(event.get("subject_id"), event.get("subjectId")),
                firstText(event.get("user_id"), event.get("userId"))
        );
    }

    private List<Map<String, Object>> normalizeEvents(ChatAsyncJob job, List<Map<String, Object>> events) {
        return (events == null ? List.<Map<String, Object>>of() : events)
                .stream()
                .map(event -> normalizeEvent(job, event))
                .filter(event -> !event.isEmpty())
                .toList();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> normalizeEvent(ChatAsyncJob job, Map<String, Object> event) {
        if (event == null || event.isEmpty()) {
            return Map.of();
        }
        String taskId = firstText(job.jobId());
        Map<String, Object> payload = event.get("payload") instanceof Map<?, ?>
                ? new LinkedHashMap<>((Map<String, Object>) event.get("payload"))
                : new LinkedHashMap<>();
        String eventType = canonicalEventType(firstText(event.get("event_type"), event.get("eventType")));
        String userId = firstText(job.userId(), event.get("user_id"), event.get("userId"), payload.get("user_id"));
        String conceptId = firstText(event.get("concept_id"), event.get("conceptId"), payload.get("concept_id"), payload.get("conceptId"));
        if (eventType.isBlank() || userId.isBlank()) {
            return Map.of();
        }
        String subjectId = firstText(
                jobSubjectId(job),
                event.get("subject_id"),
                event.get("subjectId"),
                payload.get("subject_id"),
                payload.get("notebook_id")
        );
        String sessionId = firstText(job.sessionId(), payload.get("session_id"), payload.get("sessionId"));
        String graphRunId = firstText(event.get("graph_run_id"), event.get("graphRunId"), taskId);
        String hashKey = firstText(event.get("hash_key"), event.get("hashKey"), payload.get("hash_key"), payload.get("hashKey"));
        payload.remove("userId");
        payload.remove("subjectId");
        payload.remove("sessionId");
        payload.remove("notebookId");
        payload.put("user_id", userId);
        if (!sessionId.isBlank()) {
            payload.put("session_id", sessionId);
        }
        if (!subjectId.isBlank()) {
            payload.put("subject_id", subjectId);
            payload.put("notebook_id", subjectId);
        }
        if (!conceptId.isBlank()) {
            payload.put("concept_id", conceptId);
        }
        if (!hashKey.isBlank()) {
            payload.put("hash_key", hashKey);
        }

        Map<String, Object> normalized = new LinkedHashMap<>();
        normalized.put("id", firstText(event.get("id"), deterministicEventId(taskId, eventType, userId, conceptId, hashKey, payload)));
        normalized.put("event_type", eventType);
        normalized.put("user_id", userId);
        normalized.put("subject_id", subjectId);
        normalized.put("concept_id", conceptId);
        normalized.put("graph_run_id", graphRunId);
        normalized.put("hash_key", hashKey);
        normalized.put("payload", payload);
        return normalized;
    }

    private String jobSubjectId(ChatAsyncJob job) {
        if (job == null) {
            return "";
        }
        Map<String, Object> requestPayload = job.requestPayload() == null ? Map.of() : job.requestPayload();
        return firstText(requestPayload.get("subject_id"), requestPayload.get("notebook_id"), DEFAULT_NOTEBOOK_ID);
    }

    private String canonicalEventType(String eventType) {
        String normalized = firstText(eventType)
                .replaceAll("(?<!^)(?=[A-Z])", "_")
                .toLowerCase(Locale.ROOT)
                .replace('.', '_')
                .replace('-', '_')
                .replace(' ', '_');
        if (normalized.isBlank()) {
            return "";
        }
        String alias = LEARNING_EVENT_TYPE_ALIASES.get(normalized);
        if (alias != null) {
            return alias;
        }
        return Contracts.LearningEventTypes.ALL.contains(normalized) ? normalized : "";
    }

    private String deterministicEventId(
            String taskId,
            String eventType,
            String userId,
            String conceptId,
            String hashKey,
            Map<String, Object> payload
    ) {
        String seed = String.join("\0", firstText(taskId), eventType, userId, conceptId, hashKey, payload.toString());
        return "ai_event_" + sha256(seed).substring(0, 32);
    }

    private String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exc) {
            throw new IllegalStateException("SHA-256 is required", exc);
        }
    }

    private String trimTrailingSlash(String url) {
        String normalized = firstText(url);
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized.isBlank() ? "http://localhost:8105" : normalized;
    }

    private String firstText(Object... values) {
        for (Object value : values) {
            String text = String.valueOf(value == null ? "" : value).trim();
            if (!text.isBlank()) {
                return text;
            }
        }
        return "";
    }
}
