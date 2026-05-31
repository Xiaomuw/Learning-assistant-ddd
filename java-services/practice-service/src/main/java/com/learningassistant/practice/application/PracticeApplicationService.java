package com.learningassistant.practice.application;

import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.practice.domain.PracticeAttempt;
import com.learningassistant.practice.domain.PracticeAttemptRepository;
import com.learningassistant.practice.domain.PracticePack;
import com.learningassistant.practice.domain.PracticePackRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PracticeApplicationService {
    private static final Logger LOGGER = LoggerFactory.getLogger(PracticeApplicationService.class);
    private static final String DEFAULT_SUBJECT_ID = "data-structure";
    private static final List<String> OPTION_KEYS = Contracts.QuizOptionKeys.ALL;

    private final PracticePackRepository packRepository;
    private final PracticeAttemptRepository attemptRepository;
    private final LearningEventPublisher learningEventPublisher;
    private final MasteryEvaluationRequester masteryEvaluationRequester;
    private final Clock clock;

    public PracticeApplicationService(
            PracticePackRepository packRepository,
            PracticeAttemptRepository attemptRepository,
            LearningEventPublisher learningEventPublisher,
            MasteryEvaluationRequester masteryEvaluationRequester
    ) {
        this.packRepository = packRepository;
        this.attemptRepository = attemptRepository;
        this.learningEventPublisher = learningEventPublisher;
        this.masteryEvaluationRequester = masteryEvaluationRequester;
        this.clock = Clock.systemUTC();
    }

    @Transactional(readOnly = true)
    public PracticeRecommendations recommendations(String authenticatedUserId, String userId, String subjectId, int limit) {
        requireUser(authenticatedUserId, userId);
        String normalizedSubjectId = normalizeSubjectId(subjectId);
        List<Map<String, Object>> items = packRepository.findLatestByUserIdAndSubjectId(userId, normalizedSubjectId)
                .map(PracticePack::items)
                .filter(value -> !value.isEmpty())
                .orElseGet(() -> defaultQuizItems(normalizedSubjectId, "推荐练习", boundedLimit(limit)));
        return new PracticeRecommendations(normalizedSubjectId, items.stream().limit(boundedLimit(limit)).toList());
    }

    @Transactional(readOnly = true)
    public LatestQuizBundle latestQuiz(String authenticatedUserId, String userId) {
        return latestQuiz(authenticatedUserId, userId, "");
    }

    @Transactional(readOnly = true)
    public LatestQuizBundle latestQuiz(String authenticatedUserId, String userId, String subjectId) {
        requireUser(authenticatedUserId, userId);
        String requestedSubjectId = normalizeOptional(subjectId);
        if (!requestedSubjectId.isBlank()) {
            String normalizedSubjectId = normalizeSubjectId(requestedSubjectId);
            return packRepository.findLatestByUserIdAndSubjectId(userId, normalizedSubjectId)
                    .map(pack -> new LatestQuizBundle(pack.sessionId(), pack.subjectId(), pack.items()))
                    .orElseGet(() -> new LatestQuizBundle("", normalizedSubjectId, List.of()));
        }
        return packRepository.findLatestByUserId(userId)
                .map(pack -> new LatestQuizBundle(pack.sessionId(), pack.subjectId(), pack.items()))
                .orElseGet(() -> new LatestQuizBundle("", DEFAULT_SUBJECT_ID, List.of()));
    }

    @Transactional
    public PracticePackResult createPack(
            String authenticatedUserId,
            String userId,
            String sessionId,
            String subjectId,
            String requestText,
            Map<String, Object> currentPracticeQuestion,
            List<Map<String, Object>> lastPracticePack,
            Map<String, Object> context,
            String clientRequestId
    ) {
        requireUser(authenticatedUserId, userId);
        String normalizedClientRequestId = normalizeOptional(clientRequestId);
        if (!normalizedClientRequestId.isBlank()) {
            var existing = packRepository.findByUserIdAndClientRequestId(userId, normalizedClientRequestId);
            if (existing.isPresent()) {
                return toPackResult(existing.get());
            }
        }
        String normalizedSubjectId = normalizeSubjectId(subjectId);
        String normalizedRequestText = normalizeRequestText(requestText);
        List<Map<String, Object>> items = defaultQuizItems(normalizedSubjectId, normalizedRequestText, 4);
        Map<String, Object> quizRequest = quizRequest(
                normalizedSubjectId,
                normalizedRequestText,
                items.size(),
                copyMap(currentPracticeQuestion),
                copyListOfMaps(lastPracticePack),
                copyMap(context)
        );
        PracticePack pack = new PracticePack(
                "pack_" + UUID.randomUUID().toString().replace("-", ""),
                userId,
                normalizeOptional(sessionId),
                normalizedSubjectId,
                normalizedRequestText,
                normalizedClientRequestId,
                quizRequest,
                items,
                Map.of("status", Contracts.PracticeGenerationStatuses.COMPLETED, "runtime", "java_practice_fallback"),
                List.of(),
                "已生成练习题包。",
                null,
                null
        );
        return toPackResult(packRepository.save(pack));
    }

    @Transactional
    public PracticePackResult persistGeneratedPack(
            String authenticatedUserId,
            String userId,
            String sessionId,
            String subjectId,
            String requestText,
            String clientRequestId,
            Map<String, Object> quizRequest,
            List<Map<String, Object>> items,
            Map<String, Object> generationStatus,
            List<Map<String, Object>> errors,
            String message
    ) {
        requireUser(authenticatedUserId, userId);
        String normalizedClientRequestId = normalizeOptional(clientRequestId);
        if (normalizedClientRequestId.isBlank()) {
            throw PracticeApplicationException.validation("client_request_id 不能为空");
        }
        var existing = packRepository.findByUserIdAndClientRequestId(userId, normalizedClientRequestId);
        if (existing.isPresent()) {
            return toPackResult(existing.get());
        }
        String normalizedSubjectId = normalizeSubjectId(subjectId);
        String normalizedRequestText = normalizeRequestText(requestText);
        List<Map<String, Object>> normalizedItems = normalizeGeneratedItems(items, normalizedSubjectId);
        Map<String, Object> normalizedQuizRequest = normalizeGeneratedQuizRequest(
                quizRequest,
                normalizedSubjectId,
                normalizedRequestText,
                normalizedItems.size()
        );
        Map<String, Object> normalizedGenerationStatus = normalizeGenerationStatus(generationStatus);
        PracticePack pack = new PracticePack(
                "pack_" + UUID.randomUUID().toString().replace("-", ""),
                userId,
                normalizeOptional(sessionId),
                normalizedSubjectId,
                normalizedRequestText,
                normalizedClientRequestId,
                normalizedQuizRequest,
                normalizedItems,
                normalizedGenerationStatus,
                normalizeErrors(errors),
                normalizeOptional(message).isBlank() ? "已生成练习题包。" : normalizeOptional(message),
                null,
                null
        );
        return toPackResult(packRepository.save(pack));
    }

    @Transactional
    public PracticeAttemptResult submitAttempt(
            String authenticatedUserId,
            String userId,
            String sessionId,
            String subjectId,
            Map<String, Object> quizItem,
            String selectedOption,
            String clientRequestId
    ) {
        requireUser(authenticatedUserId, userId);
        Map<String, Object> normalizedQuizItem = normalizeQuizItem(quizItem);
        String normalizedSelectedOption = normalizeOption(selectedOption, "selected_option");
        String correctOption = normalizeOption(String.valueOf(normalizedQuizItem.getOrDefault("correct_option", Contracts.QuizOptionKeys.A)), "correct_option");
        String normalizedSubjectId = normalizeSubjectId(subjectId);
        String questionId = normalizeOptional(String.valueOf(normalizedQuizItem.getOrDefault("question_id", "")));
        String idempotencyKey = idempotencyKey(
                userId,
                normalizeOptional(sessionId),
                normalizedSubjectId,
                questionId,
                normalizedQuizItem,
                normalizeOptional(clientRequestId)
        );
        var existing = attemptRepository.findByUserIdAndIdempotencyKey(userId, idempotencyKey);
        if (existing.isPresent()) {
            return toAttemptResult(existing.get(), Contracts.PracticeAttemptAnalysisStatuses.DUPLICATE);
        }
        boolean correct = normalizedSelectedOption.equals(correctOption);
        Map<String, Object> result = attemptResultPayload(
                normalizedQuizItem,
                normalizedSelectedOption,
                correctOption,
                correct,
                Contracts.PracticeAttemptAnalysisStatuses.QUEUED
        );
        PracticeAttempt attempt = new PracticeAttempt(
                "attempt_" + UUID.randomUUID().toString().replace("-", ""),
                userId,
                normalizeOptional(sessionId),
                normalizedSubjectId,
                questionId,
                normalizedQuizItem,
                normalizedSelectedOption,
                correctOption,
                correct,
                result,
                idempotencyKey,
                null
        );
        PracticeAttempt saved = attemptRepository.save(attempt);
        boolean created = saved.id().equals(attempt.id());
        if (created) {
            publishPracticeAttemptNonBlocking(saved);
            requestMasteryEvaluationNonBlocking(saved);
        }
        return toAttemptResult(
                saved,
                created
                        ? Contracts.PracticeAttemptAnalysisStatuses.QUEUED
                        : Contracts.PracticeAttemptAnalysisStatuses.DUPLICATE
        );
    }

    private void publishPracticeAttemptNonBlocking(PracticeAttempt attempt) {
        try {
            learningEventPublisher.publishPracticeAttempt(attempt);
        } catch (RuntimeException exc) {
            LOGGER.warn("practice learning event side effect failed for attempt {}", attempt.id(), exc);
        }
    }

    private void requestMasteryEvaluationNonBlocking(PracticeAttempt attempt) {
        try {
            masteryEvaluationRequester.requestPracticeAttemptEvaluation(attempt);
        } catch (RuntimeException exc) {
            LOGGER.warn("practice mastery evaluation side effect failed for attempt {}", attempt.id(), exc);
        }
    }

    private PracticePackResult toPackResult(PracticePack pack) {
        return new PracticePackResult(
                pack.subjectId(),
                pack.quizRequest(),
                null,
                pack.items(),
                pack.generationStatus(),
                pack.errors(),
                pack.message()
        );
    }

    private PracticeAttemptResult toAttemptResult(PracticeAttempt attempt, String analysisStatus) {
        Map<String, Object> result = new LinkedHashMap<>(attempt.result());
        result.put("analysis_status", analysisStatus);
        return new PracticeAttemptResult(
                Boolean.TRUE.equals(result.get("is_correct")),
                String.valueOf(result.getOrDefault("selected_option", attempt.selectedOption())),
                String.valueOf(result.getOrDefault("correct_option", attempt.correctOption())),
                String.valueOf(result.getOrDefault("explanation", "")),
                mapValue(result.get("option_rationales")),
                mapValue(result.get("memory")),
                mapValue(result.get("session_memory")),
                mapValue(result.get("mastery_evaluation")),
                String.valueOf(result.getOrDefault("personalized_feedback", "")),
                analysisStatus
        );
    }

    private Map<String, Object> attemptResultPayload(
            Map<String, Object> quizItem,
            String selectedOption,
            String correctOption,
            boolean correct,
            String analysisStatus
    ) {
        String explanation = String.valueOf(quizItem.getOrDefault("explanation", "请结合题目解析复盘相关知识点。"));
        return new LinkedHashMap<>(Map.of(
                "is_correct", correct,
                "selected_option", selectedOption,
                "correct_option", correctOption,
                "explanation", explanation,
                "option_rationales", mapValue(quizItem.get("option_rationales")),
                "memory", Map.of("weak_points", correct ? List.of() : List.of(knowledgePoint(quizItem)), "error_count", Map.of(), "recent_topics", List.of(knowledgePoint(quizItem))),
                "session_memory", Map.of(),
                "mastery_evaluation", Map.of(),
                "personalized_feedback", correct ? "回答正确，继续保持。" : "这题答错了，建议回看解析后再练一道同知识点题。",
                "analysis_status", analysisStatus
        ));
    }

    private List<Map<String, Object>> defaultQuizItems(String subjectId, String requestText, int count) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (int index = 1; index <= count; index++) {
            String point = topicFromRequest(requestText, index);
            String questionId = "java_practice_" + sha256(subjectId + "\0" + requestText + "\0" + index).substring(0, 16);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("question_id", questionId);
            item.put("question", "关于“" + point + "”的说法，哪一项更准确？");
            item.put("options", List.of(
                    Map.of("key", Contracts.QuizOptionKeys.A, "text", "它需要结合定义、适用条件和反例一起理解"),
                    Map.of("key", Contracts.QuizOptionKeys.B, "text", "只要记住一个关键词就能覆盖所有题型"),
                    Map.of("key", Contracts.QuizOptionKeys.C, "text", "它与上下文和题目条件无关"),
                    Map.of("key", Contracts.QuizOptionKeys.D, "text", "它只能通过死记硬背掌握")
            ));
            item.put("correct_option", Contracts.QuizOptionKeys.A);
            item.put("explanation", "选 A。练习时要同时关注概念定义、适用条件和常见误区。");
            item.put("option_rationales", Map.of(
                    Contracts.QuizOptionKeys.A, "覆盖定义、条件和反例，是更稳妥的学习方式。",
                    Contracts.QuizOptionKeys.B, "关键词有帮助，但不能替代理解。",
                    Contracts.QuizOptionKeys.C, "多数知识点都依赖上下文和条件。",
                    Contracts.QuizOptionKeys.D, "死记硬背不利于迁移应用。"
            ));
            item.put("knowledge_point", point);
            item.put("difficulty", "基础");
            item.put("source_type", "java_fallback");
            item.put("source_name", "practice-service");
            item.put("subject_id", subjectId);
            item.put("notebook_id", subjectId);
            item.put("hint", "先判断概念的适用条件，再排除绝对化表述。");
            items.add(item);
        }
        return items;
    }

    private Map<String, Object> quizRequest(String subjectId, String requestText, int count) {
        return quizRequest(subjectId, requestText, count, Map.of(), List.of(), Map.of());
    }

    private Map<String, Object> quizRequest(
            String subjectId,
            String requestText,
            int count,
            Map<String, Object> currentPracticeQuestion,
            List<Map<String, Object>> lastPracticePack,
            Map<String, Object> context
    ) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("is_quiz_request", true);
        request.put("action", Contracts.QuizRequestActions.GENERATE_PRACTICE_PACK);
        request.put("intent", Contracts.QuizRequestIntents.QUIZ_GENERATION);
        request.put("topic", requestText);
        request.put("subject_id", subjectId);
        request.put("notebook_id", subjectId);
        request.put("source", Contracts.QuizRequestSources.EXPLICIT_USER_INPUT);
        request.put("question_type", Contracts.QuizQuestionTypes.SINGLE_CHOICE);
        request.put("difficulty", Contracts.QuizDifficulties.ADAPTIVE);
        request.put("count", count);
        request.put("target_module", Contracts.QuizTargetModules.PRACTICE);
        request.put("need_clarification", false);
        request.put("reason", "Java practice-service fallback pack");
        request.put("current_practice_question", currentPracticeQuestion.isEmpty() ? null : currentPracticeQuestion);
        request.put("last_practice_pack", lastPracticePack);
        request.put("context", context);
        return request;
    }

    private Map<String, Object> normalizeGeneratedQuizRequest(
            Map<String, Object> quizRequest,
            String subjectId,
            String requestText,
            int count
    ) {
        Map<String, Object> normalized = quizRequest == null || quizRequest.isEmpty()
                ? quizRequest(subjectId, requestText, count)
                : new LinkedHashMap<>(quizRequest);
        normalized.put("is_quiz_request", true);
        normalized.put("action", normalizeQuizRequestEnum(
                normalized.get("action"),
                Contracts.QuizRequestActions.GENERATE_PRACTICE_PACK,
                Contracts.QuizRequestActions.ALL,
                "quiz_request.action"
        ));
        normalized.put("intent", normalizeQuizRequestEnum(
                normalized.get("intent"),
                Contracts.QuizRequestIntents.QUIZ_GENERATION,
                Contracts.QuizRequestIntents.ALL,
                "quiz_request.intent"
        ));
        normalized.put("source", normalizeQuizRequestEnum(
                normalized.get("source"),
                Contracts.QuizRequestSources.EXPLICIT_USER_INPUT,
                Contracts.QuizRequestSources.ALL,
                "quiz_request.source"
        ));
        normalized.put("question_type", normalizeQuizRequestEnum(
                normalized.get("question_type"),
                Contracts.QuizQuestionTypes.SINGLE_CHOICE,
                Contracts.QuizQuestionTypes.ALL,
                "quiz_request.question_type"
        ));
        normalized.put("difficulty", normalizeQuizRequestEnum(
                normalized.get("difficulty"),
                Contracts.QuizDifficulties.ADAPTIVE,
                Contracts.QuizDifficulties.ALL,
                "quiz_request.difficulty"
        ));
        normalized.put("target_module", normalizeQuizRequestEnum(
                normalized.get("target_module"),
                Contracts.QuizTargetModules.PRACTICE,
                Contracts.QuizTargetModules.ALL,
                "quiz_request.target_module"
        ));
        if (normalizeOptional(String.valueOf(normalized.getOrDefault("topic", ""))).isBlank()) {
            normalized.put("topic", requestText);
        }
        normalized.put("subject_id", subjectId);
        normalized.put("notebook_id", subjectId);
        normalized.put("count", normalizeQuizRequestCount(normalized.get("count"), count));
        return normalized;
    }

    private String normalizeQuizRequestEnum(Object value, String fallback, List<String> allowedValues, String fieldName) {
        String normalized = normalizeOptional(String.valueOf(value == null ? "" : value)).toLowerCase(Locale.ROOT);
        if (normalized.isBlank()) {
            return fallback;
        }
        if (!allowedValues.contains(normalized)) {
            throw PracticeApplicationException.validation(fieldName + " 必须是 OpenAPI 枚举值");
        }
        return normalized;
    }

    private int normalizeQuizRequestCount(Object value, int fallback) {
        if (value == null || normalizeOptional(String.valueOf(value)).isBlank()) {
            return boundedQuizRequestCount(fallback);
        }
        if (!(value instanceof Number number)) {
            throw PracticeApplicationException.validation("quiz_request.count 必须是 1 到 10 的整数");
        }
        double raw = number.doubleValue();
        if (!Double.isFinite(raw) || raw != Math.rint(raw)) {
            throw PracticeApplicationException.validation("quiz_request.count 必须是 1 到 10 的整数");
        }
        int normalized = number.intValue();
        if (normalized < 1 || normalized > 10) {
            throw PracticeApplicationException.validation("quiz_request.count 必须是 1 到 10 的整数");
        }
        return normalized;
    }

    private int boundedQuizRequestCount(int count) {
        return Math.max(1, Math.min(count <= 0 ? 1 : count, 10));
    }

    private Map<String, Object> normalizeQuizItem(Map<String, Object> quizItem) {
        if (quizItem == null || quizItem.isEmpty()) {
            throw PracticeApplicationException.validation("quiz_item 不能为空");
        }
        String question = normalizeOptional(String.valueOf(quizItem.getOrDefault("question", "")));
        if (question.isBlank()) {
            throw PracticeApplicationException.validation("quiz_item.question 不能为空");
        }
        Map<String, Object> normalized = new LinkedHashMap<>(quizItem);
        normalized.put("question", question);
        String correctOption = normalizeOption(String.valueOf(quizItem.getOrDefault("correct_option", Contracts.QuizOptionKeys.A)), "correct_option");
        normalized.put("correct_option", correctOption);
        if (quizItem.containsKey("options")) {
            List<Map<String, Object>> options = normalizeOptions(quizItem.get("options"));
            requireCorrectOptionInOptions(correctOption, options);
            normalized.put("options", options);
        }
        return normalized;
    }

    private List<Map<String, Object>> normalizeGeneratedItems(List<Map<String, Object>> items, String subjectId) {
        if (items == null || items.isEmpty()) {
            throw PracticeApplicationException.validation("items 不能为空");
        }
        List<Map<String, Object>> normalized = new ArrayList<>();
        for (int itemIndex = 0; itemIndex < items.size(); itemIndex += 1) {
            Map<String, Object> item = items.get(itemIndex);
            if (item == null || item.isEmpty()) {
                throw PracticeApplicationException.validation("items[" + itemIndex + "] 不能为空");
            }
            Map<String, Object> copy = normalizeQuizItem(item);
            requireCompleteGeneratedOptions(copy);
            copy.put("subject_id", subjectId);
            copy.put("notebook_id", subjectId);
            copy.put("source_type", "ai_worker");
            copy.put("source_name", "QuestionGenerationGraph");
            normalized.add(copy);
        }
        return List.copyOf(normalized);
    }

    private List<Map<String, Object>> normalizeOptions(Object value) {
        if (!(value instanceof List<?> rawOptions)) {
            throw PracticeApplicationException.validation("options 必须是数组");
        }
        List<Map<String, Object>> normalized = new ArrayList<>();
        for (int optionIndex = 0; optionIndex < rawOptions.size(); optionIndex += 1) {
            Object item = rawOptions.get(optionIndex);
            if (!(item instanceof Map<?, ?> rawOption) || rawOption.isEmpty()) {
                throw PracticeApplicationException.validation("options[" + optionIndex + "] 不能为空");
            }
            Map<String, Object> copy = new LinkedHashMap<>();
            rawOption.forEach((key, optionValue) -> {
                if (key != null) {
                    copy.put(String.valueOf(key), optionValue);
                }
            });
            copy.put("key", normalizeOption(String.valueOf(copy.getOrDefault("key", "")), "options.key"));
            normalized.add(copy);
        }
        return List.copyOf(normalized);
    }

    private void requireCorrectOptionInOptions(String correctOption, List<Map<String, Object>> options) {
        if (options.isEmpty()) {
            return;
        }
        boolean present = options.stream()
                .map(option -> normalizeOptional(String.valueOf(option.getOrDefault("key", ""))))
                .anyMatch(correctOption::equals);
        if (!present) {
            throw PracticeApplicationException.validation("correct_option 必须匹配 options.key");
        }
    }

    private void requireCompleteGeneratedOptions(Map<String, Object> quizItem) {
        Object rawOptions = quizItem.get("options");
        if (!(rawOptions instanceof List<?> options) || options.size() != OPTION_KEYS.size()) {
            throw PracticeApplicationException.validation("options 必须完整且唯一包含 A/B/C/D");
        }
        Map<String, String> textByKey = new LinkedHashMap<>();
        for (Object item : options) {
            if (!(item instanceof Map<?, ?> option)) {
                throw PracticeApplicationException.validation("options 必须完整且唯一包含 A/B/C/D");
            }
            String key = normalizeOptional(option.get("key") == null ? "" : String.valueOf(option.get("key")));
            String text = normalizeOptional(option.get("text") == null ? "" : String.valueOf(option.get("text")));
            if (!OPTION_KEYS.contains(key) || textByKey.containsKey(key)) {
                throw PracticeApplicationException.validation("options 必须完整且唯一包含 A/B/C/D");
            }
            if (text.isBlank()) {
                throw PracticeApplicationException.validation("options.text 不能为空");
            }
            textByKey.put(key, text);
        }
        if (!textByKey.keySet().containsAll(OPTION_KEYS)) {
            throw PracticeApplicationException.validation("options 必须完整且唯一包含 A/B/C/D");
        }
    }

    private List<Map<String, Object>> normalizeErrors(List<Map<String, Object>> errors) {
        List<Map<String, Object>> normalized = new ArrayList<>();
        for (Map<String, Object> error : errors == null ? List.<Map<String, Object>>of() : errors) {
            if (error != null && !error.isEmpty()) {
                normalized.add(new LinkedHashMap<>(error));
            }
        }
        return List.copyOf(normalized);
    }

    private Map<String, Object> normalizeGenerationStatus(Map<String, Object> generationStatus) {
        Map<String, Object> normalized = new LinkedHashMap<>(
                generationStatus == null ? Map.of() : generationStatus
        );
        normalized.put("status", normalizePracticeGenerationStatus(normalized.get("status")));
        normalized.putIfAbsent("runtime", "python_ai_worker");
        normalizeGenerationStatusMapField(normalized, "metrics");
        normalizeGenerationStatusMapField(normalized, "tool_invocation_trace");
        return normalized;
    }

    @SuppressWarnings("unchecked")
    private void normalizeGenerationStatusMapField(Map<String, Object> generationStatus, String fieldName) {
        if (!generationStatus.containsKey(fieldName)) {
            return;
        }
        Object value = generationStatus.get(fieldName);
        if (!(value instanceof Map<?, ?> raw)) {
            generationStatus.put(fieldName, Map.of());
            return;
        }
        Map<String, Object> normalized = new LinkedHashMap<>();
        raw.forEach((key, item) -> {
            if (key != null) {
                normalized.put(String.valueOf(key), item);
            }
        });
        generationStatus.put(fieldName, normalized);
    }

    private String normalizePracticeGenerationStatus(Object value) {
        String status = normalizeOptional(String.valueOf(value == null ? "" : value)).toLowerCase(Locale.ROOT);
        if (status.isBlank()) {
            return Contracts.PracticeGenerationStatuses.COMPLETED;
        }
        if (!Contracts.PracticeGenerationStatuses.ALL.contains(status)) {
            throw PracticeApplicationException.validation(
                    "generation_status.status 必须是 completed/failed/degraded/needs_clarification"
            );
        }
        return status;
    }

    private String requireUser(String authenticatedUserId, String requestUserId) {
        String authenticated = normalizeOptional(authenticatedUserId);
        if (authenticated.isBlank()) {
            throw PracticeApplicationException.unauthorized("请先登录");
        }
        String requested = normalizeOptional(requestUserId);
        if (requested.isBlank()) {
            throw PracticeApplicationException.validation("缺少 user_id");
        }
        if (!authenticated.equals(requested)) {
            throw PracticeApplicationException.forbidden("不能访问其他用户的练习数据");
        }
        return authenticated;
    }

    private String normalizeSubjectId(String subjectId) {
        String normalized = normalizeOptional(subjectId);
        return normalized.isBlank() ? DEFAULT_SUBJECT_ID : normalized;
    }

    private String normalizeRequestText(String requestText) {
        String normalized = normalizeOptional(requestText);
        return normalized.isBlank() ? "AI补题" : normalized;
    }

    private String normalizeOption(String value, String fieldName) {
        String option = normalizeOptional(value).toUpperCase(Locale.ROOT);
        if (!OPTION_KEYS.contains(option)) {
            throw PracticeApplicationException.validation(fieldName + " 必须是 A/B/C/D");
        }
        return option;
    }

    private int boundedLimit(int limit) {
        return Math.max(1, Math.min(limit <= 0 ? 4 : limit, 8));
    }

    private String idempotencyKey(
            String userId,
            String sessionId,
            String subjectId,
            String questionId,
            Map<String, Object> quizItem,
            String clientRequestId
    ) {
        if (!clientRequestId.isBlank()) {
            return "client:" + clientRequestId;
        }
        String question = String.valueOf(quizItem.getOrDefault("question", ""));
        return "attempt:" + sha256(userId + "\0" + sessionId + "\0" + subjectId + "\0" + questionId + "\0" + question);
    }

    private String topicFromRequest(String requestText, int index) {
        String normalized = normalizeRequestText(requestText)
                .replace("给我", "")
                .replace("出题", "")
                .replace("练习", "")
                .trim();
        if (normalized.isBlank() || "AI补题".equals(normalized)) {
            return "核心概念 " + index;
        }
        return normalized.length() > 40 ? normalized.substring(0, 40) : normalized;
    }

    private String knowledgePoint(Map<String, Object> quizItem) {
        String point = normalizeOptional(String.valueOf(quizItem.getOrDefault("knowledge_point", "")));
        return point.isBlank() ? "待复习知识点" : point;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> mapValue(Object value) {
        return value instanceof Map<?, ?> ? (Map<String, Object>) value : Map.of();
    }

    private Map<String, Object> copyMap(Map<String, Object> value) {
        return value == null || value.isEmpty() ? Map.of() : new LinkedHashMap<>(value);
    }

    private List<Map<String, Object>> copyListOfMaps(List<Map<String, Object>> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> copied = new ArrayList<>();
        for (Map<String, Object> value : values) {
            if (value != null && !value.isEmpty()) {
                copied.add(new LinkedHashMap<>(value));
            }
        }
        return List.copyOf(copied);
    }

    private String normalizeOptional(String value) {
        return String.valueOf(value == null ? "" : value).trim();
    }

    private String firstNonBlank(Object... values) {
        for (Object value : values) {
            String normalized = normalizeOptional(String.valueOf(value == null ? "" : value));
            if (!normalized.isBlank()) {
                return normalized;
            }
        }
        return DEFAULT_SUBJECT_ID;
    }

    private String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exc) {
            throw new IllegalStateException("SHA-256 digest is unavailable", exc);
        }
    }

    public record PracticeRecommendations(String subjectId, List<Map<String, Object>> items) {
    }

    public record LatestQuizBundle(String sessionId, String subjectId, List<Map<String, Object>> quizItems) {
    }

    public record PracticePackResult(
            String subjectId,
            Map<String, Object> quizRequest,
            Map<String, Object> quizClarification,
            List<Map<String, Object>> items,
            Map<String, Object> generationStatus,
            List<Map<String, Object>> errors,
            String message
    ) {
    }

    public record PracticeAttemptResult(
            boolean correct,
            String selectedOption,
            String correctOption,
            String explanation,
            Map<String, Object> optionRationales,
            Map<String, Object> memory,
            Map<String, Object> sessionMemory,
            Map<String, Object> masteryEvaluation,
            String personalizedFeedback,
            String analysisStatus
    ) {
    }
}
