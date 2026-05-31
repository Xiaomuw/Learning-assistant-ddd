package com.learningassistant.mastery.infrastructure.conversation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.InternalAiJobResponse;
import com.learningassistant.contracts.generated.Contracts.MasteryEvaluationRequest;
import com.learningassistant.mastery.application.MasteryEvaluationBatch;
import com.learningassistant.mastery.application.MasteryEvaluationRequester;
import com.learningassistant.mastery.domain.LearningEvent;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ConversationMasteryEvaluationRequester implements MasteryEvaluationRequester {
    private static final Logger LOGGER = LoggerFactory.getLogger(ConversationMasteryEvaluationRequester.class);
    private static final Map<String, String> LEARNING_EVENT_TYPE_ALIASES = Map.of(
            "practice_attempt", Contracts.LearningEventTypes.PRACTICE_ATTEMPT_SUBMITTED,
            "practice_attempted", Contracts.LearningEventTypes.PRACTICE_ATTEMPT_SUBMITTED,
            "qa_answered", Contracts.LearningEventTypes.QUESTION_ANSWERED,
            "qa_exposure", Contracts.LearningEventTypes.EVIDENCE_USED
    );

    private final String conversationServiceUrl;
    private final long timeoutMs;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public ConversationMasteryEvaluationRequester(
            @Value("${mastery.evaluation-trigger.conversation-service-url:http://localhost:8103}") String conversationServiceUrl,
            @Value("${mastery.evaluation-trigger.timeout-ms:1500}") long timeoutMs,
            @Qualifier("masteryConversationHttpClient") HttpClient httpClient,
            ObjectMapper objectMapper
    ) {
        this.conversationServiceUrl = trimTrailingSlash(conversationServiceUrl);
        this.timeoutMs = Math.max(250, timeoutMs);
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
    }

    @Override
    public void requestEvaluation(MasteryEvaluationBatch batch) {
        if (batch == null || batch.events() == null || batch.events().isEmpty()) {
            return;
        }
        try {
            Contracts.ApiOperation operation = Contracts.InternalApiOperations.START_MASTERY_EVALUATION;
            Contracts.ApiRequest apiRequest = Contracts.buildRequest(
                    operation,
                    Map.of(),
                    Map.of(),
                    payload(batch)
            );
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(conversationServiceUrl + apiRequest.path()))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("Content-Type", "application/json")
                    .method(apiRequest.method(), HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(apiRequest.body())))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (!Contracts.isExpectedSuccessStatus(apiRequest, response.statusCode())) {
                throw new IllegalStateException("conversation-service rejected mastery evaluation trigger with status " + response.statusCode());
            }
            InternalAiJobResponse accepted = objectMapper.readValue(response.body(), InternalAiJobResponse.class);
            if (!accepted(apiRequest, response.statusCode(), accepted)) {
                throw new IllegalStateException("conversation-service returned invalid mastery evaluation trigger response");
            }
        } catch (JsonProcessingException exc) {
            throw new IllegalStateException("failed to serialize or parse mastery evaluation trigger", exc);
        } catch (IllegalStateException exc) {
            throw exc;
        } catch (InterruptedException exc) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while posting mastery evaluation trigger", exc);
        } catch (Exception exc) {
            LOGGER.warn("failed to request scheduled mastery evaluation for user {}", batch.userId(), exc);
            throw new IllegalStateException("failed to request scheduled mastery evaluation", exc);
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

    private MasteryEvaluationRequest payload(MasteryEvaluationBatch batch) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("learning_events", batch.events().stream().map(this::eventPayload).toList());
        payload.put("consumed_signal_ids", batch.events().stream().map(LearningEvent::id).toList());
        payload.put("trigger_source", "mastery-service-scheduler");

        return new MasteryEvaluationRequest(
                batch.clientRequestId(),
                null,
                payload,
                batch.question(),
                batch.sessionId(),
                batch.subjectId(),
                batch.userId()
        );
    }

    private Map<String, Object> eventPayload(LearningEvent event) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", event.id());
        payload.put("event_type", canonicalEventType(event.eventType()));
        payload.put("user_id", event.userId());
        payload.put("subject_id", event.subjectId());
        payload.put("concept_id", event.conceptId());
        payload.put("graph_run_id", event.graphRunId());
        payload.put("hash_key", event.hashKey());
        payload.put("payload", event.payload());
        return payload;
    }

    private String trimTrailingSlash(String url) {
        String normalized = textValue(url);
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized.isBlank() ? "http://localhost:8103" : normalized;
    }

    private String canonicalEventType(Object value) {
        String normalized = textValue(value)
                .replaceAll("(?<!^)(?=[A-Z])", "_")
                .toLowerCase(Locale.ROOT)
                .replace('.', '_')
                .replace('-', '_')
                .replace(' ', '_');
        String alias = LEARNING_EVENT_TYPE_ALIASES.get(normalized);
        if (alias != null) {
            return alias;
        }
        return Contracts.LearningEventTypes.ALL.contains(normalized) ? normalized : "";
    }

    private String textValue(Object value) {
        return String.valueOf(value == null ? "" : value).trim();
    }
}
