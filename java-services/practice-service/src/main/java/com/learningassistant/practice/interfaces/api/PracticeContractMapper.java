package com.learningassistant.practice.interfaces.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.LatestQuizResponse;
import com.learningassistant.contracts.generated.Contracts.InternalPracticePackResponse;
import com.learningassistant.contracts.generated.Contracts.InternalPracticeGenerationStatus;
import com.learningassistant.contracts.generated.Contracts.InternalQuizClarificationPanel;
import com.learningassistant.contracts.generated.Contracts.InternalQuizItem;
import com.learningassistant.contracts.generated.Contracts.InternalQuizRequestResolution;
import com.learningassistant.contracts.generated.Contracts.MasteryEvaluationResult;
import com.learningassistant.contracts.generated.Contracts.MasteryScoreBreakdown;
import com.learningassistant.contracts.generated.Contracts.Memory;
import com.learningassistant.contracts.generated.Contracts.PracticeAttemptResponse;
import com.learningassistant.contracts.generated.Contracts.PracticeGenerationStatus;
import com.learningassistant.contracts.generated.Contracts.PracticePackResponse;
import com.learningassistant.contracts.generated.Contracts.PracticeRecommendationsResponse;
import com.learningassistant.contracts.generated.Contracts.QuizClarificationPanel;
import com.learningassistant.contracts.generated.Contracts.QuizItem;
import com.learningassistant.contracts.generated.Contracts.QuizRequestResolution;
import com.learningassistant.contracts.generated.Contracts.SessionMemory;
import com.learningassistant.practice.application.PracticeApplicationService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class PracticeContractMapper {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final Set<String> MASTERY_EVALUATION_REQUIRED_KEYS = Set.of(
            "subject_id",
            "knowledge_point",
            "answer_type",
            "normalized_answer",
            "is_correct",
            "score",
            "mastery_score",
            "mastery_level",
            "weak_points",
            "feedback",
            "score_breakdown",
            "retrieval_diagnosis",
            "reference_doc_count"
    );
    private static final Set<String> MASTERY_EVALUATION_ANSWER_TYPES = Set.of("mcq", "blank", "short_answer");
    private static final Set<String> MASTERY_SCORE_BREAKDOWN_REQUIRED_KEYS = Set.of(
            "accuracy",
            "completeness",
            "understanding_depth",
            "confidence",
            "rag_doc_count",
            "low_confidence",
            "issues"
    );
    private static final Set<String> PRACTICE_GENERATION_STATUS_KEYS = Set.of(
            "ai_generation_failed",
            "ai_task_id",
            "conversation_job_id",
            "degraded_reason",
            "empty_generation",
            "fallback_count",
            "generated_count",
            "metrics",
            "model_name",
            "needs_clarification",
            "partial",
            "persisted_count",
            "quality_passed",
            "requested_count",
            "retry_count",
            "runtime",
            "source",
            "status",
            "tool_invocation_trace"
    );

    private PracticeContractMapper() {
    }

    static PracticeRecommendationsResponse recommendations(PracticeApplicationService.PracticeRecommendations result) {
        return new PracticeRecommendationsResponse(quizItems(result.items()), result.subjectId());
    }

    static LatestQuizResponse latestQuiz(PracticeApplicationService.LatestQuizBundle result) {
        return new LatestQuizResponse(quizItems(result.quizItems()), result.sessionId(), result.subjectId());
    }

    static PracticePackResponse practicePack(PracticeApplicationService.PracticePackResult result) {
        return new PracticePackResponse(
                result.errors(),
                practiceGenerationStatus(result.generationStatus()),
                quizItems(result.items()),
                result.message(),
                quizClarification(result.quizClarification()),
                quizRequest(result.quizRequest()),
                result.subjectId()
        );
    }

    static InternalPracticePackResponse internalPracticePack(PracticeApplicationService.PracticePackResult result) {
        return new InternalPracticePackResponse(
                result.errors(),
                internalPracticeGenerationStatus(result.generationStatus()),
                internalQuizItems(result.items()),
                result.message(),
                internalQuizClarification(result.quizClarification()),
                internalQuizRequest(result.quizRequest()),
                result.subjectId()
        );
    }

    static Map<String, Object> quizItemPayload(QuizItem value) {
        return value == null ? Map.of() : mapValue(OBJECT_MAPPER.convertValue(value, Map.class));
    }

    static List<Map<String, Object>> quizItemsPayload(List<QuizItem> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        return values.stream()
                .map(PracticeContractMapper::quizItemPayload)
                .filter(item -> !item.isEmpty())
                .toList();
    }

    static Map<String, Object> internalQuizItemPayload(InternalQuizItem value) {
        return value == null ? Map.of() : mapValue(OBJECT_MAPPER.convertValue(value, Map.class));
    }

    static List<Map<String, Object>> internalQuizItemsPayload(List<InternalQuizItem> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        return values.stream()
                .map(PracticeContractMapper::internalQuizItemPayload)
                .filter(item -> !item.isEmpty())
                .toList();
    }

    static Map<String, Object> internalQuizRequestPayload(InternalQuizRequestResolution value) {
        return value == null ? Map.of() : mapValue(OBJECT_MAPPER.convertValue(value, Map.class));
    }

    static Map<String, Object> generationStatusPayload(InternalPracticeGenerationStatus value) {
        if (value == null) {
            return Map.of();
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        putIfNotNull(payload, "ai_generation_failed", value.aiGenerationFailed());
        putIfNotNull(payload, "ai_task_id", value.aiTaskId());
        putIfNotNull(payload, "conversation_job_id", value.conversationJobId());
        putIfNotNull(payload, "degraded_reason", value.degradedReason());
        putIfNotNull(payload, "empty_generation", value.emptyGeneration());
        putIfNotNull(payload, "fallback_count", value.fallbackCount());
        putIfNotNull(payload, "generated_count", value.generatedCount());
        putIfNotNull(payload, "metrics", value.metrics());
        putIfNotNull(payload, "model_name", value.modelName());
        putIfNotNull(payload, "needs_clarification", value.needsClarification());
        putIfNotNull(payload, "partial", value.partial());
        putIfNotNull(payload, "persisted_count", value.persistedCount());
        putIfNotNull(payload, "quality_passed", value.qualityPassed());
        putIfNotNull(payload, "requested_count", value.requestedCount());
        putIfNotNull(payload, "retry_count", value.retryCount());
        putIfNotNull(payload, "runtime", value.runtime());
        putIfNotNull(payload, "source", value.source());
        putIfNotNull(payload, "status", value.status());
        putIfNotNull(payload, "tool_invocation_trace", value.toolInvocationTrace());
        payload.putAll(value.additionalProperties());
        return payload;
    }

    static PracticeAttemptResponse attempt(PracticeApplicationService.PracticeAttemptResult result) {
        return new PracticeAttemptResponse(
                result.analysisStatus(),
                result.correctOption(),
                result.explanation(),
                result.correct(),
                masteryEvaluation(result.masteryEvaluation()),
                memory(result.memory()),
                stringMap(result.optionRationales()),
                result.personalizedFeedback(),
                result.selectedOption(),
                sessionMemory(result.sessionMemory())
        );
    }

    private static List<QuizItem> quizItems(List<Map<String, Object>> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        return values.stream()
                .filter(item -> item != null && !item.isEmpty())
                .map(item -> OBJECT_MAPPER.convertValue(item, QuizItem.class))
                .toList();
    }

    private static List<InternalQuizItem> internalQuizItems(List<Map<String, Object>> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        return values.stream()
                .filter(item -> item != null && !item.isEmpty())
                .map(item -> OBJECT_MAPPER.convertValue(item, InternalQuizItem.class))
                .toList();
    }

    private static QuizRequestResolution quizRequest(Map<String, Object> value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        return OBJECT_MAPPER.convertValue(value, QuizRequestResolution.class);
    }

    private static InternalQuizRequestResolution internalQuizRequest(Map<String, Object> value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        return OBJECT_MAPPER.convertValue(value, InternalQuizRequestResolution.class);
    }

    private static QuizClarificationPanel quizClarification(Map<String, Object> value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        return OBJECT_MAPPER.convertValue(value, QuizClarificationPanel.class);
    }

    private static InternalQuizClarificationPanel internalQuizClarification(Map<String, Object> value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        return OBJECT_MAPPER.convertValue(value, InternalQuizClarificationPanel.class);
    }

    private static MasteryEvaluationResult masteryEvaluation(Map<String, Object> value) {
        if (value == null || !value.keySet().containsAll(MASTERY_EVALUATION_REQUIRED_KEYS)) {
            return null;
        }
        if (!stringValue(value.get("answer_type")) || !stringValue(value.get("mastery_level"))) {
            return null;
        }
        String answerType = text(value.get("answer_type"));
        if (!MASTERY_EVALUATION_ANSWER_TYPES.contains(answerType)) {
            return null;
        }
        String masteryLevel = text(value.get("mastery_level"));
        if (!Contracts.KnowledgeMasteryLevels.ALL.contains(masteryLevel)) {
            return null;
        }
        if (!stringValue(value.get("subject_id"))
                || !stringValue(value.get("knowledge_point"))
                || !stringValue(value.get("normalized_answer"))
                || !stringValue(value.get("feedback"))
                || !stringValue(value.get("retrieval_diagnosis"))
                || !(value.get("is_correct") instanceof Boolean)
                || !(value.get("score") instanceof Number)
                || !(value.get("mastery_score") instanceof Number)
                || !integerValue(value.get("reference_doc_count"))
                || !stringListValue(value.get("weak_points"))
                || !validScoreBreakdown(value.get("score_breakdown"))) {
            return null;
        }
        return new MasteryEvaluationResult(
                answerType,
                optionalText(value.get("chapter_id")),
                optionalText(value.get("concept_id")),
                optionalText(value.get("concept_mapping_status")),
                optionalText(value.get("concept_name")),
                text(value.get("feedback")),
                (Boolean) value.get("is_correct"),
                text(value.get("knowledge_point")),
                masteryLevel,
                doubleValue(value.get("mastery_score")),
                text(value.get("normalized_answer")),
                integerNumber(value.get("reference_doc_count")),
                text(value.get("retrieval_diagnosis")),
                doubleValue(value.get("score")),
                scoreBreakdown(value.get("score_breakdown")),
                text(value.get("subject_id")),
                optionalText(value.get("topic_id")),
                stringList(value.get("weak_points"))
        );
    }

    private static PracticeGenerationStatus practiceGenerationStatus(Map<String, Object> value) {
        Map<String, Object> payload = statusPayload(value);
        if (payload.isEmpty()) {
            return null;
        }
        PracticeGenerationStatus status = new PracticeGenerationStatus(
                booleanValue(payload.get("ai_generation_failed")),
                optionalText(payload.get("ai_task_id")),
                optionalText(payload.get("conversation_job_id")),
                optionalText(payload.get("degraded_reason")),
                booleanValue(payload.get("empty_generation")),
                integerNumber(payload.get("fallback_count")),
                integerNumber(payload.get("generated_count")),
                mapValue(payload.get("metrics")),
                optionalText(payload.get("model_name")),
                booleanValue(payload.get("needs_clarification")),
                booleanValue(payload.get("partial")),
                integerNumber(payload.get("persisted_count")),
                booleanValue(payload.get("quality_passed")),
                integerNumber(payload.get("requested_count")),
                integerNumber(payload.get("retry_count")),
                optionalText(payload.get("runtime")),
                optionalText(payload.get("source")),
                optionalText(payload.get("status")),
                mapValue(payload.get("tool_invocation_trace"))
        );
        copyAdditionalProperties(status, payload, PRACTICE_GENERATION_STATUS_KEYS);
        return status;
    }

    private static InternalPracticeGenerationStatus internalPracticeGenerationStatus(Map<String, Object> value) {
        Map<String, Object> payload = statusPayload(value);
        if (payload.isEmpty()) {
            return null;
        }
        InternalPracticeGenerationStatus status = new InternalPracticeGenerationStatus(
                booleanValue(payload.get("ai_generation_failed")),
                optionalText(payload.get("ai_task_id")),
                optionalText(payload.get("conversation_job_id")),
                optionalText(payload.get("degraded_reason")),
                booleanValue(payload.get("empty_generation")),
                integerNumber(payload.get("fallback_count")),
                integerNumber(payload.get("generated_count")),
                mapValue(payload.get("metrics")),
                optionalText(payload.get("model_name")),
                booleanValue(payload.get("needs_clarification")),
                booleanValue(payload.get("partial")),
                integerNumber(payload.get("persisted_count")),
                booleanValue(payload.get("quality_passed")),
                integerNumber(payload.get("requested_count")),
                integerNumber(payload.get("retry_count")),
                optionalText(payload.get("runtime")),
                optionalText(payload.get("source")),
                optionalText(payload.get("status")),
                mapValue(payload.get("tool_invocation_trace"))
        );
        copyAdditionalProperties(status, payload, PRACTICE_GENERATION_STATUS_KEYS);
        return status;
    }

    private static Map<String, Object> statusPayload(Map<String, Object> value) {
        if (value == null || value.isEmpty()) {
            return Map.of();
        }
        String status = optionalText(value.get("status"));
        if (!status.isBlank() && !Contracts.PracticeGenerationStatuses.ALL.contains(status)) {
            return Map.of();
        }
        return value;
    }

    private static boolean validScoreBreakdown(Object value) {
        if (!(value instanceof Map<?, ?> raw) || !raw.keySet().containsAll(MASTERY_SCORE_BREAKDOWN_REQUIRED_KEYS)) {
            return false;
        }
        return raw.get("accuracy") instanceof Number
                && raw.get("completeness") instanceof Number
                && raw.get("understanding_depth") instanceof Number
                && raw.get("confidence") instanceof Number
                && integerValue(raw.get("rag_doc_count"))
                && raw.get("low_confidence") instanceof Boolean
                && stringListValue(raw.get("issues"));
    }

    private static MasteryScoreBreakdown scoreBreakdown(Object value) {
        if (!(value instanceof Map<?, ?> raw)) {
            return null;
        }
        return new MasteryScoreBreakdown(
                doubleValue(raw.get("accuracy")),
                doubleValue(raw.get("completeness")),
                doubleValue(raw.get("confidence")),
                stringList(raw.get("issues")),
                (Boolean) raw.get("low_confidence"),
                integerNumber(raw.get("rag_doc_count")),
                doubleValue(raw.get("understanding_depth"))
        );
    }

    private static Memory memory(Map<String, Object> value) {
        Map<String, Object> payload = value == null ? Map.of() : value;
        return new Memory(
                integerMap(payload.get("error_count")),
                text(payload.get("last_session")),
                stringList(payload.get("recent_topics")),
                stringList(payload.get("weak_points"))
        );
    }

    private static SessionMemory sessionMemory(Map<String, Object> value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        return new SessionMemory(
                optionalText(value.get("active_topic")),
                optionalText(value.get("current_goal")),
                optionalText(value.get("last_question_type")),
                optionalText(value.get("last_updated_at")),
                stringList(value.get("open_loops")),
                stringList(value.get("resolved_points")),
                optionalText(value.get("summary_text"))
        );
    }

    private static Map<String, Integer> integerMap(Object value) {
        if (!(value instanceof Map<?, ?> raw)) {
            return Map.of();
        }
        Map<String, Integer> normalized = new LinkedHashMap<>();
        raw.forEach((key, item) -> {
            if (key != null && item instanceof Number number) {
                normalized.put(String.valueOf(key), number.intValue());
            }
        });
        return normalized;
    }

    private static Map<String, String> stringMap(Object value) {
        if (!(value instanceof Map<?, ?> raw)) {
            return Map.of();
        }
        Map<String, String> normalized = new LinkedHashMap<>();
        raw.forEach((key, item) -> {
            if (key != null && item != null) {
                normalized.put(String.valueOf(key), String.valueOf(item));
            }
        });
        return normalized;
    }

    private static Map<String, Object> mapValue(Object value) {
        if (!(value instanceof Map<?, ?> raw)) {
            return Map.of();
        }
        Map<String, Object> normalized = new LinkedHashMap<>();
        raw.forEach((key, item) -> {
            if (key != null && item != null) {
                normalized.put(String.valueOf(key), item);
            }
        });
        return normalized;
    }

    private static List<String> stringList(Object value) {
        if (!(value instanceof List<?> raw)) {
            return List.of();
        }
        return raw.stream()
                .filter(item -> item != null && !String.valueOf(item).isBlank())
                .map(String::valueOf)
                .toList();
    }

    private static boolean stringValue(Object value) {
        return value instanceof String;
    }

    private static boolean stringListValue(Object value) {
        return value instanceof List<?> raw && raw.stream().allMatch(String.class::isInstance);
    }

    private static boolean integerValue(Object value) {
        return value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long;
    }

    private static Double doubleValue(Object value) {
        return value instanceof Number number ? number.doubleValue() : null;
    }

    private static Integer integerNumber(Object value) {
        return value instanceof Number number ? number.intValue() : null;
    }

    private static Boolean booleanValue(Object value) {
        return value instanceof Boolean bool ? bool : null;
    }

    private static void putIfNotNull(Map<String, Object> payload, String key, Object value) {
        if (value != null) {
            payload.put(key, value);
        }
    }

    private static void copyAdditionalProperties(
            PracticeGenerationStatus target,
            Map<String, Object> source,
            Set<String> knownKeys
    ) {
        source.forEach((key, value) -> {
            if (key != null && !knownKeys.contains(key) && value != null) {
                target.putAdditionalProperty(key, value);
            }
        });
    }

    private static void copyAdditionalProperties(
            InternalPracticeGenerationStatus target,
            Map<String, Object> source,
            Set<String> knownKeys
    ) {
        source.forEach((key, value) -> {
            if (key != null && !knownKeys.contains(key) && value != null) {
                target.putAdditionalProperty(key, value);
            }
        });
    }

    private static String optionalText(Object value) {
        String text = text(value);
        return text.isBlank() ? null : text;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
