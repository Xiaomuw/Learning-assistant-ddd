package com.learningassistant.conversation.infrastructure.messaging;

import com.learningassistant.contracts.chat.ChatResponse;
import com.learningassistant.contracts.chat.MemoryPayload;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.conversation.application.MasteryLearningEventPublisher;
import com.learningassistant.conversation.application.PracticePackRecorder;
import com.learningassistant.conversation.domain.ChatAsyncJob;
import com.learningassistant.conversation.domain.ChatJobRepository;
import com.learningassistant.conversation.domain.ChatJobStatus;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class AiResultListener {
    private static final Logger LOGGER = LoggerFactory.getLogger(AiResultListener.class);
    private static final String DEFAULT_NOTEBOOK_ID = "data-structure";
    private static final Set<String> QA_OUTPUT_EVENT_TYPES = Set.of(
            Contracts.LearningEventTypes.QUESTION_ANSWERED,
            Contracts.LearningEventTypes.CONCEPT_EXPLAINED,
            Contracts.LearningEventTypes.EVIDENCE_USED,
            Contracts.LearningEventTypes.TOOL_FALLBACK_USED,
            Contracts.LearningEventTypes.INSUFFICIENT_EVIDENCE,
            Contracts.LearningEventTypes.ANSWER_REPAIRED
    );
    private static final Set<String> MASTERY_OUTPUT_EVENT_TYPES = Set.of(
            Contracts.LearningEventTypes.MASTERY_UPDATED,
            Contracts.LearningEventTypes.NEXT_STEP_RECOMMENDED
    );
    private static final Set<String> NON_QA_RESULT_QUESTION_TYPES = Set.of(
            Contracts.ChatResponseQuestionTypes.SIMPLE_FACT,
            Contracts.ChatResponseQuestionTypes.META_TOOL_USAGE,
            Contracts.ChatResponseQuestionTypes.PRACTICE_GENERATION,
            Contracts.ChatResponseQuestionTypes.MASTERY_EVALUATION
    );
    private static final Set<String> NON_QA_RESULT_ROUTES = Set.of(
            Contracts.ChatResponseRoutes.FAST,
            Contracts.ChatResponseRoutes.LIMITED,
            Contracts.ChatResponseRoutes.META,
            Contracts.ChatResponseRoutes.PRACTICE,
            Contracts.ChatResponseRoutes.MASTERY
    );
    private static final Map<String, String> LEARNING_EVENT_TYPE_ALIASES = Map.of(
            "practice_attempt", Contracts.LearningEventTypes.PRACTICE_ATTEMPT_SUBMITTED,
            "practice_attempted", Contracts.LearningEventTypes.PRACTICE_ATTEMPT_SUBMITTED,
            "qa_answered", Contracts.LearningEventTypes.QUESTION_ANSWERED,
            "qa_exposure", Contracts.LearningEventTypes.EVIDENCE_USED
    );

    private final ChatJobRepository chatJobRepository;
    private final MasteryLearningEventPublisher masteryLearningEventPublisher;
    private final PracticePackRecorder practicePackRecorder;

    public AiResultListener(
            ChatJobRepository chatJobRepository,
            MasteryLearningEventPublisher masteryLearningEventPublisher,
            PracticePackRecorder practicePackRecorder
    ) {
        this.chatJobRepository = chatJobRepository;
        this.masteryLearningEventPublisher = masteryLearningEventPublisher;
        this.practicePackRecorder = practicePackRecorder;
    }

    @Transactional
    @RabbitListener(queues = "${learning.ai.queue.qa-result}")
    public void onQaResult(Contracts.AiTaskResult result) {
        ChatAsyncJob job = completeOrFail(result, ResultChannel.QA);
        publishQaLearningEventsAfterCommit(job, result);
    }

    @Transactional
    @RabbitListener(queues = "${learning.ai.queue.practice-result}")
    public void onPracticeResult(Contracts.AiTaskResult result) {
        ChatAsyncJob job = completeOrFail(result, ResultChannel.PRACTICE_GENERATION);
        recordPracticePackAfterCommit(job, normalizedPracticeResult(job, result));
    }

    @Transactional
    @RabbitListener(queues = "${learning.ai.queue.mastery-result}")
    public void onMasteryResult(Contracts.AiTaskResult result) {
        ChatAsyncJob job = completeOrFail(result, ResultChannel.MASTERY_EVALUATION);
        publishMasteryLearningEventsAfterCommit(job, result);
    }

    private ChatAsyncJob completeOrFail(Contracts.AiTaskResult result, ResultChannel channel) {
        if (result == null || result.taskId() == null || result.taskId().isBlank()) {
            throw new AmqpRejectAndDontRequeueException(
                    "AI result violates AsyncAPI contract: task_id must be non-blank"
            );
        }
        ChatAsyncJob job = chatJobRepository.findByJobId(result.taskId()).orElse(null);
        if (job == null) {
            return null;
        }
        if (job.status() != ChatJobStatus.PENDING) {
            LOGGER.info("ignoring AI result for terminal chat job {} with status {}", job.jobId(), job.status());
            return null;
        }
        if (!resultChannelMatchesJob(job, channel)) {
            markFailedPendingOnly(result.taskId(), resultChannelMismatchError(job, channel));
            return null;
        }
        if (!completed(result)) {
            if (!failed(result)) {
                markFailedPendingOnly(result.taskId(), invalidResultStatusError(job, result.status()));
                return null;
            }
            markFailedPendingOnly(result.taskId(), workerFailureError(job, result));
            return null;
        }
        Map<String, Object> policyError = resultPolicyError(job, result);
        if (!policyError.isEmpty()) {
            markFailedPendingOnly(result.taskId(), policyError);
            return null;
        }
        Contracts.AiTaskResult completionResult = normalizedResultForCompletion(job, result);
        if (chatJobRepository.markCompleted(result.taskId(), responseFromResult(job, completionResult))) {
            return job;
        }
        LOGGER.info("ignoring AI result for chat job {} because pending transition was already consumed", job.jobId());
        return null;
    }

    private boolean resultChannelMatchesJob(ChatAsyncJob job, ResultChannel channel) {
        return switch (channel) {
            case QA -> qaJob(job);
            case PRACTICE_GENERATION -> practiceGenerationJob(job);
            case MASTERY_EVALUATION -> masteryEvaluationJob(job);
        };
    }

    private Map<String, Object> resultChannelMismatchError(ChatAsyncJob job, ResultChannel channel) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", "ai_result_route_mismatch");
        error.put("error", "AI result channel does not match the pending chat job route.");
        error.put("reason", "ai_result_route_mismatch");
        error.put("retryable", false);
        error.put("request_id", job.requestId());
        error.put("task_id", job.jobId());
        error.put("job_id", job.jobId());
        error.put("result_channel", channel.routingKey);
        error.put("job_route", jobBoundaryRoute(job));
        return error;
    }

    private void markFailedPendingOnly(String jobId, Map<String, Object> error) {
        if (!chatJobRepository.markFailed(jobId, error)) {
            LOGGER.info("ignoring failed AI result for chat job {} because pending transition was already consumed", jobId);
        }
    }

    private Map<String, Object> resultPolicyError(ChatAsyncJob job, Contracts.AiTaskResult result) {
        Map<String, Object> responseContractError = responseContractError(job, result);
        if (!responseContractError.isEmpty()) {
            return responseContractError;
        }
        if (practiceGenerationJob(job)) {
            return practiceGenerationContractError(job, result);
        }
        if (!qaJob(job)) {
            return Map.of();
        }
        if (notebookOnlyQaJob(job) && resultUsesExternalSources(result)) {
            return sourcePolicyViolation(
                    job,
                    "notebook_only_external_source_used",
                    "notebook_only 请求禁止联网搜索；conversation-service 已拒绝该 AI 结果。"
            );
        }
        if (notebookOnlyQaJob(job) && notebookOnlyLacksEvidence(result)) {
            return sourcePolicyViolation(
                    job,
                    "notebook_only_insufficient_evidence_violation",
                    "notebook_only 请求缺少 notebook 证据，不能返回普通回答。"
            );
        }
        if (externalEvidenceMergedIntoAnswer(result) && !externalEvidenceJudgeAcceptedForMergedEvidence(result)) {
            return externalEvidencePolicyViolation(
                    job,
                    "external_evidence_requires_judge",
                    "联网证据必须先通过 external evidence judge，才能合并进最终回答证据。"
            );
        }
        return Map.of();
    }

    private Map<String, Object> responseContractError(ChatAsyncJob job, Contracts.AiTaskResult result) {
        Map<String, Object> finalResponse = result.finalResponse() == null ? Map.of() : result.finalResponse();
        String questionType = stringValue(finalResponse, "question_type", "").trim();
        if (!questionType.isBlank() && !Contracts.ChatResponseQuestionTypes.ALL.contains(questionType)) {
            return aiResultContractViolation(
                    job,
                    "final_response.question_type",
                    "AI result final_response.question_type must match the public ChatResponse contract enum."
            );
        }
        String route = stringValue(finalResponse, "route", "").trim();
        if (!route.isBlank() && !Contracts.ChatResponseRoutes.ALL.contains(route)) {
            return aiResultContractViolation(
                    job,
                    "final_response.route",
                    "AI result final_response.route must match the public ChatResponse contract enum."
            );
        }
        Map<String, Object> routeClassificationError = resultRouteClassificationError(job, questionType, route);
        if (!routeClassificationError.isEmpty()) {
            return routeClassificationError;
        }
        Map<String, Object> qaClassificationError = qaResultClassificationError(job, questionType, route);
        if (!qaClassificationError.isEmpty()) {
            return qaClassificationError;
        }
        return Map.of();
    }

    private Map<String, Object> resultRouteClassificationError(
            ChatAsyncJob job,
            String questionType,
            String route
    ) {
        if (!practiceGenerationJob(job) && !masteryEvaluationJob(job)) {
            return Map.of();
        }
        String expectedQuestionType = requiredQuestionTypeForJobRoute(job);
        if (!questionType.isBlank() && !expectedQuestionType.equals(questionType)) {
            return aiResultContractViolation(
                    job,
                    "final_response.question_type",
                    "AI result final_response.question_type must match the durable chat job route."
            );
        }
        String expectedRoute = requiredPublicRouteForJobRoute(job);
        if (!route.isBlank() && !expectedRoute.equals(route)) {
            return aiResultContractViolation(
                    job,
                    "final_response.route",
                    "AI result final_response.route must match the durable chat job route."
            );
        }
        return Map.of();
    }

    private Map<String, Object> qaResultClassificationError(
            ChatAsyncJob job,
            String questionType,
            String route
    ) {
        if (!qaJob(job)) {
            return Map.of();
        }
        if (!questionType.isBlank() && NON_QA_RESULT_QUESTION_TYPES.contains(questionType)) {
            return aiResultContractViolation(
                    job,
                    "final_response.question_type",
                    "QA AI result cannot claim a direct, practice, meta, or mastery boundary classification."
            );
        }
        if (!route.isBlank() && NON_QA_RESULT_ROUTES.contains(route)) {
            return aiResultContractViolation(
                    job,
                    "final_response.route",
                    "QA AI result cannot claim a direct, practice, meta, or mastery boundary route."
            );
        }
        return Map.of();
    }

    private String requiredQuestionTypeForJobRoute(ChatAsyncJob job) {
        if (practiceGenerationJob(job)) {
            return Contracts.ChatResponseQuestionTypes.PRACTICE_GENERATION;
        }
        return Contracts.ChatResponseQuestionTypes.MASTERY_EVALUATION;
    }

    private String requiredPublicRouteForJobRoute(ChatAsyncJob job) {
        if (practiceGenerationJob(job)) {
            return Contracts.ChatResponseRoutes.PRACTICE;
        }
        return Contracts.ChatResponseRoutes.MASTERY;
    }

    private Map<String, Object> aiResultContractViolation(ChatAsyncJob job, String field, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", "ai_result_contract_violation");
        error.put("error", message);
        error.put("reason", "chat_response_contract_violation");
        error.put("retryable", false);
        error.put("request_id", job.requestId());
        error.put("task_id", job.jobId());
        error.put("job_id", job.jobId());
        error.put("field", field);
        return error;
    }

    private boolean practiceGenerationJob(ChatAsyncJob job) {
        return "PRACTICE_GENERATION".equals(jobBoundaryRoute(job));
    }

    private Map<String, Object> practiceGenerationContractError(ChatAsyncJob job, Contracts.AiTaskResult result) {
        Map<String, Object> finalResponse = result.finalResponse() == null ? Map.of() : result.finalResponse();
        Map<String, Object> generationStatus = mapValue(finalResponse, "generation_status");
        String status = stringValue(generationStatus, "status", Contracts.PracticeGenerationStatuses.COMPLETED);
        if (!Contracts.PracticeGenerationStatuses.ALL.contains(status)) {
            return practiceGenerationViolation(job, "generation_status.status", "practice generation status must match the public contract enum.");
        }
        if (Contracts.PracticeGenerationStatuses.FAILED.equals(status)) {
            return practiceGenerationViolation(job, "generation_status.status", "practice generation failed status cannot complete a mobile chat job.");
        }
        if (Contracts.PracticeGenerationStatuses.NEEDS_CLARIFICATION.equals(status)) {
            return Map.of();
        }
        List<Contracts.AiQuizItem> quizItems = result.quizItems() == null ? List.of() : result.quizItems();
        if (quizItems.isEmpty()) {
            return practiceGenerationViolation(job, "quiz_items", "practice generation result must include quiz_items unless it needs clarification.");
        }
        for (int itemIndex = 0; itemIndex < quizItems.size(); itemIndex += 1) {
            Contracts.AiQuizItem item = quizItems.get(itemIndex);
            if (item == null) {
                return practiceGenerationViolation(job, "quiz_items[" + itemIndex + "]", "practice quiz item must be an object.");
            }
            String question = stringValue(item.question()).trim();
            if (question.isBlank()) {
                return practiceGenerationViolation(job, "quiz_items[" + itemIndex + "].question", "practice quiz question must be non-empty.");
            }
            String correctOption = stringValue(item.correctOption()).trim();
            if (!Contracts.QuizOptionKeys.ALL.contains(correctOption)) {
                return practiceGenerationViolation(job, "quiz_items[" + itemIndex + "].correct_option", "practice quiz correct_option must be A/B/C/D.");
            }
            Map<String, Object> optionError = practiceOptionsContractError(job, item, itemIndex, correctOption);
            if (!optionError.isEmpty()) {
                return optionError;
            }
        }
        return Map.of();
    }

    private Map<String, Object> practiceOptionsContractError(
            ChatAsyncJob job,
            Contracts.AiQuizItem item,
            int itemIndex,
            String correctOption
    ) {
        List<Contracts.AiQuizOption> options = item.options() == null ? List.of() : item.options();
        if (options.size() != Contracts.QuizOptionKeys.ALL.size()) {
            return practiceGenerationViolation(job, "quiz_items[" + itemIndex + "].options", "practice quiz options must contain exactly A/B/C/D.");
        }
        Set<String> optionKeys = new java.util.LinkedHashSet<>();
        for (int optionIndex = 0; optionIndex < options.size(); optionIndex += 1) {
            Contracts.AiQuizOption option = options.get(optionIndex);
            if (option == null) {
                return practiceGenerationViolation(job, "quiz_items[" + itemIndex + "].options[" + optionIndex + "]", "practice quiz option must be an object.");
            }
            String key = stringValue(option.key()).trim();
            if (!Contracts.QuizOptionKeys.ALL.contains(key) || !optionKeys.add(key)) {
                return practiceGenerationViolation(job, "quiz_items[" + itemIndex + "].options[" + optionIndex + "].key", "practice quiz options must contain exactly A/B/C/D.");
            }
            if (stringValue(option.text()).trim().isBlank()) {
                return practiceGenerationViolation(job, "quiz_items[" + itemIndex + "].options[" + optionIndex + "].text", "practice quiz option text must be non-empty.");
            }
        }
        if (!optionKeys.containsAll(Contracts.QuizOptionKeys.ALL)) {
            return practiceGenerationViolation(job, "quiz_items[" + itemIndex + "].options", "practice quiz options must contain exactly A/B/C/D.");
        }
        if (!optionKeys.contains(correctOption)) {
            return practiceGenerationViolation(job, "quiz_items[" + itemIndex + "].correct_option", "practice quiz correct_option must match one of options.key.");
        }
        return Map.of();
    }

    private Map<String, Object> practiceGenerationViolation(ChatAsyncJob job, String field, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", "practice_generation_contract_violation");
        error.put("error", message);
        error.put("reason", "practice_generation_result_contract_violation");
        error.put("retryable", false);
        error.put("request_id", job.requestId());
        error.put("task_id", job.jobId());
        error.put("job_id", job.jobId());
        error.put("field", field);
        return error;
    }

    private boolean qaJob(ChatAsyncJob job) {
        String route = jobBoundaryRoute(job);
        return "QA_GRAPH".equals(route) || "REALTIME_OR_FRESH".equals(route);
    }

    private boolean masteryEvaluationJob(ChatAsyncJob job) {
        return "MASTERY_EVALUATION".equals(jobBoundaryRoute(job));
    }

    private String jobBoundaryRoute(ChatAsyncJob job) {
        if (job == null) {
            return "";
        }
        Map<String, Object> payload = job.requestPayload() == null ? Map.of() : job.requestPayload();
        return firstText(payload.get("route"), job.route());
    }

    private boolean notebookOnlyQaJob(ChatAsyncJob job) {
        Map<String, Object> payload = job.requestPayload() == null ? Map.of() : job.requestPayload();
        return qaJob(job) && Contracts.SourcePolicies.NOTEBOOK_ONLY.equals(stringValue(payload, "source_policy", ""));
    }

    private Map<String, Object> sourcePolicyViolation(ChatAsyncJob job, String reason, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", "source_policy_violation");
        error.put("error", message);
        error.put("reason", reason);
        error.put("retryable", false);
        error.put("request_id", job.requestId());
        error.put("task_id", job.jobId());
        error.put("job_id", job.jobId());
        return error;
    }

    private Map<String, Object> externalEvidencePolicyViolation(ChatAsyncJob job, String reason, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", "external_evidence_policy_violation");
        error.put("error", message);
        error.put("reason", reason);
        error.put("retryable", false);
        error.put("request_id", job.requestId());
        error.put("task_id", job.jobId());
        error.put("job_id", job.jobId());
        return error;
    }

    private boolean resultUsesExternalSources(Contracts.AiTaskResult result) {
        Map<String, Object> finalResponse = result.finalResponse() == null ? Map.of() : result.finalResponse();
        if (Boolean.TRUE.equals(booleanValue(finalResponse, "web_search_attempted"))
                || Boolean.TRUE.equals(booleanValue(finalResponse, "web_search_used"))) {
            return true;
        }
        String sourceUsage = stringValue(finalResponse, "source_usage", "").toLowerCase();
        if ("web".equals(sourceUsage) || "mixed".equals(sourceUsage) || "external".equals(sourceUsage)) {
            return true;
        }
        if (!listValue(finalResponse, "external_tool_calls").isEmpty()) {
            return true;
        }
        if (hasExternalEvidenceRefs(result)) {
            return true;
        }
        if (hasExternalEvidenceObjects(finalResponse)) {
            return true;
        }
        return traceUsesWeb(result.toolInvocationTrace()) || traceUsesWeb(mapValue(finalResponse, "tool_invocation_trace"));
    }

    private boolean externalEvidenceMergedIntoAnswer(Contracts.AiTaskResult result) {
        Map<String, Object> finalResponse = result.finalResponse() == null ? Map.of() : result.finalResponse();
        String answerMode = stringValue(mapValue(finalResponse, "ui_payload"), "answer_mode", "").toLowerCase();
        if (answerMode.contains("insufficient")) {
            return false;
        }
        if (finalResponseDeclaresExternalSource(finalResponse)) {
            return true;
        }
        return hasExternalEvidenceRefs(result) || hasExternalEvidenceObjects(finalResponse);
    }

    private boolean hasExternalEvidenceRefs(Contracts.AiTaskResult result) {
        return !externalEvidenceRefs(result).isEmpty();
    }

    private Set<String> externalEvidenceRefs(Contracts.AiTaskResult result) {
        Set<String> refs = new LinkedHashSet<>();
        Map<String, Object> finalResponse = result.finalResponse() == null ? Map.of() : result.finalResponse();
        boolean answerDeclaresExternalSource = finalResponseDeclaresExternalSource(finalResponse);
        if (result.evidenceRefs() != null) {
            result.evidenceRefs().stream()
                    .map(this::normalizedRef)
                    .filter(ref -> !ref.isBlank())
                    .filter(ref -> isExternalEvidenceRef(ref, answerDeclaresExternalSource))
                    .forEach(refs::add);
        }
        refs.addAll(externalEvidenceObjectRefs(finalResponse, "evidence"));
        refs.addAll(externalEvidenceObjectRefs(finalResponse, "answer_evidence"));
        refs.addAll(externalEvidenceObjectRefs(finalResponse, "evidence_chunks"));
        return refs;
    }

    private boolean finalResponseDeclaresExternalSource(Map<String, Object> finalResponse) {
        String sourceUsage = stringValue(finalResponse, "source_usage", "").toLowerCase(Locale.ROOT);
        if ("web".equals(sourceUsage) || "mixed".equals(sourceUsage) || "external".equals(sourceUsage)) {
            return true;
        }
        if (Boolean.TRUE.equals(booleanValue(finalResponse, "web_search_used"))) {
            return true;
        }
        return !listValue(finalResponse, "external_tool_calls").isEmpty();
    }

    private boolean isExternalEvidenceRef(String ref) {
        return isExternalEvidenceRef(ref, false);
    }

    private boolean isExternalEvidenceRef(String ref, boolean includeLegacyExternalRefs) {
        String normalized = ref.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("web:")
                || normalized.startsWith("web://")
                || normalized.startsWith("external:")
                || normalized.startsWith("external://")
                || normalized.startsWith("http://")
                || normalized.startsWith("https://")) {
            return true;
        }
        return includeLegacyExternalRefs
                && (normalized.startsWith("web-") || normalized.startsWith("external-"));
    }

    private boolean hasExternalEvidenceObjects(Map<String, Object> finalResponse) {
        return hasExternalEvidenceObjects(finalResponse, "evidence")
                || hasExternalEvidenceObjects(finalResponse, "answer_evidence")
                || hasExternalEvidenceObjects(finalResponse, "evidence_chunks");
    }

    private Set<String> externalEvidenceObjectRefs(Map<String, Object> source, String key) {
        Set<String> refs = new LinkedHashSet<>();
        for (Map<String, Object> item : listValue(source, key)) {
            if (isExternalEvidenceObject(item)) {
                String ref = evidenceRef(item);
                if (!ref.isBlank()) {
                    refs.add(ref);
                }
            }
        }
        return refs;
    }

    private boolean hasExternalEvidenceObjects(Map<String, Object> source, String key) {
        for (Map<String, Object> item : listValue(source, key)) {
            if (isExternalEvidenceObject(item)) {
                return true;
            }
        }
        return false;
    }

    private boolean isExternalEvidenceObject(Map<String, Object> item) {
        String sourceType = stringValue(item, "source_type", stringValue(item, "sourceType", ""))
                .toLowerCase(Locale.ROOT);
        if ("web".equals(sourceType)
                || "external".equals(sourceType)
                || "internet".equals(sourceType)
                || "search_result".equals(sourceType)) {
            return true;
        }
        String sourceId = stringValue(item, "source_id", stringValue(item, "sourceId", ""))
                .toLowerCase(Locale.ROOT);
        return sourceType.isBlank() && (sourceId.startsWith("http://") || sourceId.startsWith("https://"));
    }

    private String evidenceRef(Map<String, Object> item) {
        return firstText(
                item.get("id"),
                item.get("evidence_id"),
                item.get("evidenceId"),
                item.get("source_id"),
                item.get("sourceId")
        );
    }

    private boolean externalEvidenceJudgeAcceptedForMergedEvidence(Contracts.AiTaskResult result) {
        Map<String, Object> judgement = externalEvidenceJudgement(result);
        if (!externalEvidenceJudgeAccepted(judgement)) {
            return false;
        }
        Set<String> usableRefs = externalEvidenceUsableRefs(result, judgement);
        if (usableRefs.isEmpty()) {
            return true;
        }
        Set<String> mergedRefs = externalEvidenceRefs(result);
        return !mergedRefs.isEmpty() && usableRefs.containsAll(mergedRefs);
    }

    private Map<String, Object> externalEvidenceJudgement(Contracts.AiTaskResult result) {
        Map<String, Object> judgement = result.externalEvidenceJudgement() == null ? Map.of() : result.externalEvidenceJudgement();
        if (judgement.isEmpty()) {
            judgement = mapValue(result.finalResponse() == null ? Map.of() : result.finalResponse(), "external_evidence_judgement");
        }
        return judgement;
    }

    private boolean externalEvidenceJudgeAccepted(Map<String, Object> judgement) {
        String status = stringValue(judgement, "status", "").toLowerCase();
        return Boolean.TRUE.equals(booleanValue(judgement, "accepted"))
                || Boolean.TRUE.equals(booleanValue(judgement, "sufficient"))
                || "strong".equals(status)
                || "partial".equals(status)
                || "sufficient".equals(status)
                || "accepted".equals(status);
    }

    private Set<String> externalEvidenceUsableRefs(Contracts.AiTaskResult result, Map<String, Object> judgement) {
        Map<String, Object> finalResponse = result.finalResponse() == null ? Map.of() : result.finalResponse();
        Map<String, Object> gate = mapValue(finalResponse, "external_evidence_gate");
        Set<String> refs = new LinkedHashSet<>();
        refs.addAll(stringSet(gate.get("usable_evidence_refs")));
        refs.addAll(stringSet(judgement.get("usable_evidence_refs")));
        refs.addAll(stringSet(judgement.get("evidence_refs")));
        return refs;
    }

    private Set<String> stringSet(Object value) {
        Set<String> values = new LinkedHashSet<>();
        if (value instanceof Collection<?> collection) {
            collection.stream()
                    .map(this::normalizedRef)
                    .filter(ref -> !ref.isBlank())
                    .forEach(values::add);
            return values;
        }
        String ref = normalizedRef(value);
        if (!ref.isBlank()) {
            values.add(ref);
        }
        return values;
    }

    private String normalizedRef(Object value) {
        return String.valueOf(value == null ? "" : value).trim();
    }

    private boolean traceUsesWeb(Map<String, Object> trace) {
        if (trace == null || trace.isEmpty()) {
            return false;
        }
        if (Boolean.TRUE.equals(booleanValue(trace, "didUseWebSearch"))) {
            return true;
        }
        return listContainsWebTool(trace, "toolCalls") || listContainsWebTool(trace, "tool_calls");
    }

    private boolean listContainsWebTool(Map<String, Object> source, String key) {
        for (Map<String, Object> item : listValue(source, key)) {
            String haystack = String.join(" ",
                    stringValue(item, "name", ""),
                    stringValue(item, "tool", ""),
                    stringValue(item, "capability", ""),
                    stringValue(item, "provider", "")
            ).toLowerCase();
            if (haystack.contains("web_search")
                    || haystack.contains("tavily")
                    || haystack.contains("serpapi")
                    || haystack.contains("internet_search")
                    || haystack.contains("browser_search")) {
                return true;
            }
        }
        return false;
    }

    private boolean notebookOnlyLacksEvidence(Contracts.AiTaskResult result) {
        if (result.evidenceRefs() != null && !result.evidenceRefs().isEmpty()) {
            return false;
        }
        Map<String, Object> finalResponse = result.finalResponse() == null ? Map.of() : result.finalResponse();
        String answerMode = stringValue(mapValue(finalResponse, "ui_payload"), "answer_mode", "").toLowerCase();
        if (answerMode.contains("insufficient")) {
            return false;
        }
        String answer = stringValue(finalResponse, "final_answer", stringValue(finalResponse, "answer", ""));
        return !answer.isBlank();
    }

    private void recordPracticePackAfterCommit(ChatAsyncJob job, Contracts.AiTaskResult result) {
        if (job == null || !completed(result) || result.quizItems() == null || result.quizItems().isEmpty()) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    recordPracticePack(job, result);
                }
            });
            return;
        }
        recordPracticePack(job, result);
    }

    private void recordPracticePack(ChatAsyncJob job, Contracts.AiTaskResult result) {
        try {
            practicePackRecorder.recordGeneratedPack(job, result);
        } catch (RuntimeException exc) {
            LOGGER.warn("failed to persist generated practice pack for task {}", result.taskId(), exc);
        }
    }

    private void publishMasteryLearningEventsAfterCommit(ChatAsyncJob job, Contracts.AiTaskResult result) {
        publishLearningEventsAfterCommit(job, result, masteryOutputEvents(job, result.learningEvents()), "mastery");
    }

    private void publishQaLearningEventsAfterCommit(ChatAsyncJob job, Contracts.AiTaskResult result) {
        publishLearningEventsAfterCommit(job, result, qaOutputEvents(job, result.learningEvents()), "qa");
    }

    private void publishLearningEventsAfterCommit(
            ChatAsyncJob job,
            Contracts.AiTaskResult result,
            List<Map<String, Object>> outputEvents,
            String resultType
    ) {
        if (job == null || !completed(result) || outputEvents.isEmpty()) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publishLearningEvents(job, outputEvents, resultType);
                }
            });
            return;
        }
        publishLearningEvents(job, outputEvents, resultType);
    }

    private void publishLearningEvents(ChatAsyncJob job, List<Map<String, Object>> outputEvents, String resultType) {
        try {
            masteryLearningEventPublisher.publishLearningEvents(
                    job,
                    outputEvents
            );
        } catch (RuntimeException exc) {
            LOGGER.warn("failed to publish {} learning events for task {}", resultType, job.jobId(), exc);
        }
    }

    private List<Map<String, Object>> qaOutputEvents(ChatAsyncJob job, List<Map<String, Object>> learningEvents) {
        return learningEventsByType(job, learningEvents, QA_OUTPUT_EVENT_TYPES);
    }

    private List<Map<String, Object>> masteryOutputEvents(ChatAsyncJob job, List<Map<String, Object>> learningEvents) {
        return learningEventsByType(job, learningEvents, MASTERY_OUTPUT_EVENT_TYPES);
    }

    private List<Map<String, Object>> learningEventsByType(
            ChatAsyncJob job,
            List<Map<String, Object>> learningEvents,
            Set<String> allowedEventTypes
    ) {
        return (learningEvents == null ? List.<Map<String, Object>>of() : learningEvents)
                .stream()
                .map(event -> normalizedOutputEvent(job, event, allowedEventTypes))
                .filter(event -> !event.isEmpty())
                .toList();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> normalizedOutputEvent(
            ChatAsyncJob job,
            Map<String, Object> event,
            Set<String> allowedEventTypes
    ) {
        if (event == null || event.isEmpty()) {
            return Map.of();
        }
        String eventType = canonicalEventType(stringValue(event, "event_type", stringValue(event, "eventType", "")));
        if (!allowedEventTypes.contains(eventType)) {
            return Map.of();
        }
        Map<String, Object> payload = event.get("payload") instanceof Map<?, ?>
                ? new LinkedHashMap<>((Map<String, Object>) event.get("payload"))
                : new LinkedHashMap<>();
        String userId = firstText(job == null ? "" : job.userId(), event.get("user_id"), event.get("userId"), payload.get("user_id"));
        if (userId.isBlank()) {
            return Map.of();
        }
        String subjectId = firstText(
                jobSubjectId(job),
                event.get("subject_id"),
                event.get("subjectId"),
                payload.get("subject_id"),
                payload.get("notebook_id")
        );
        String sessionId = firstText(job == null ? "" : job.sessionId(), payload.get("session_id"), payload.get("sessionId"));
        payload.remove("userId");
        payload.remove("subjectId");
        payload.remove("sessionId");
        payload.remove("notebookId");
        payload.put("user_id", userId);
        if (!subjectId.isBlank()) {
            payload.put("subject_id", subjectId);
            payload.put("notebook_id", subjectId);
        }
        if (!sessionId.isBlank()) {
            payload.put("session_id", sessionId);
        }
        Map<String, Object> normalized = new LinkedHashMap<>(event);
        normalized.remove("eventType");
        normalized.remove("userId");
        normalized.remove("subjectId");
        normalized.remove("sessionId");
        normalized.remove("session_id");
        normalized.remove("notebookId");
        normalized.remove("notebook_id");
        normalized.put("event_type", eventType);
        normalized.put("user_id", userId);
        if (!subjectId.isBlank()) {
            normalized.put("subject_id", subjectId);
        }
        if (!sessionId.isBlank()) {
            normalized.put("session_id", sessionId);
        }
        normalized.put("payload", payload);
        return normalized;
    }

    private String jobSubjectId(ChatAsyncJob job) {
        if (job == null) {
            return "";
        }
        if (job.requestPayload() == null) {
            return DEFAULT_NOTEBOOK_ID;
        }
        return firstText(job.requestPayload().get("subject_id"), job.requestPayload().get("notebook_id"), DEFAULT_NOTEBOOK_ID);
    }

    private String canonicalEventType(String eventType) {
        String normalized = eventType == null
                ? ""
                : eventType.trim()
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

    private ChatResponse responseFromResult(ChatAsyncJob job, Contracts.AiTaskResult result) {
        Map<String, Object> finalResponse = result.finalResponse() == null ? Map.of() : result.finalResponse();
        String answer = stringValue(finalResponse, "final_answer", stringValue(finalResponse, "answer", ""));
        String questionType = firstText(finalResponse.get("question_type"), defaultQuestionTypeForJob(job));
        String route = firstText(finalResponse.get("route"), defaultRouteForJob(job));
        Map<String, Object> explanation = mapValue(finalResponse, "explanation");
        if (explanation.isEmpty()) {
            explanation = Map.of("topic", "AI 回答", "thinking", answer, "steps", List.of(answer), "mistakes", "", "similar", List.of());
        }
        return new ChatResponse(
                job.sessionId(),
                questionType,
                route,
                answer,
                explanation,
                practiceGenerationJob(job)
                        ? quizItemPayloads(normalizedPracticeQuizItems(job, result.quizItems()))
                        : quizItemPayloads(result.quizItems()),
                practiceGenerationJob(job)
                        ? normalizedPracticeQuizRequest(job, mapValue(finalResponse, "quiz_request"))
                        : mapValue(finalResponse, "quiz_request"),
                mapValue(finalResponse, "quiz_clarification"),
                MemoryPayload.empty(),
                Contracts.ChatResponseStatuses.COMPLETED,
                job.jobId(),
                job.requestId(),
                null,
                false,
                listValue(finalResponse, "tool_calls"),
                listValue(finalResponse, "external_tool_calls"),
                toolInvocationTrace(result, finalResponse),
                booleanValue(finalResponse, "web_search_attempted"),
                booleanValue(finalResponse, "web_search_used"),
                stringValue(finalResponse, "web_search_error", null),
                listValue(finalResponse, "trace_records"),
                stringValue(finalResponse, "execution_mode", "async_ai_worker"),
                stringValue(finalResponse, "reasoning_summary", null),
                stringValue(finalResponse, "source_usage", null),
                mapValue(finalResponse, "selected_model_profile"),
                stringValue(finalResponse, "primary_model_id", null),
                stringValue(finalResponse, "fallback_model_id", null),
                booleanValue(finalResponse, "fallback_used"),
                stringValue(finalResponse, "fallback_reason", null),
                listValue(finalResponse, "model_attempts"),
                integerValue(finalResponse, "model_latency_ms", metricsValue(result, "latency_ms")),
                stringValue(finalResponse, "streaming_mode", "sync"),
                integerValue(finalResponse, "streaming_token_count", 0),
                stringValue(finalResponse, "streaming_degraded_reason", null),
                booleanValue(finalResponse, "degraded", false)
        );
    }

    private Contracts.AiTaskResult normalizedResultForCompletion(ChatAsyncJob job, Contracts.AiTaskResult result) {
        if (job != null && practiceGenerationJob(job)) {
            return normalizedPracticeResult(job, result);
        }
        return result;
    }

    private Contracts.AiTaskResult normalizedPracticeResult(ChatAsyncJob job, Contracts.AiTaskResult result) {
        if (job == null || result == null || !practiceGenerationJob(job)) {
            return result;
        }
        Map<String, Object> finalResponse = result.finalResponse() == null ? Map.of() : result.finalResponse();
        Map<String, Object> normalizedFinalResponse = new LinkedHashMap<>(finalResponse);
        normalizedFinalResponse.put("quiz_request", normalizedPracticeQuizRequest(job, mapValue(finalResponse, "quiz_request")));
        List<Contracts.AiQuizItem> quizItems = result.quizItems() == null
                ? null
                : normalizedPracticeQuizItems(job, result.quizItems());
        if (normalizedFinalResponse.equals(finalResponse)
                && (result.quizItems() == null || quizItemPayloads(quizItems).equals(quizItemPayloads(result.quizItems())))) {
            return result;
        }
        return new Contracts.AiTaskResult(
                result.error(),
                result.evidenceRefs(),
                result.externalEvidenceJudgement(),
                normalizedFinalResponse,
                result.learningEvents(),
                result.metrics(),
                quizItems,
                result.status(),
                result.taskId(),
                result.toolInvocationTrace()
        );
    }

    private Map<String, Object> normalizedPracticeQuizRequest(
            ChatAsyncJob job,
            Map<String, Object> quizRequest
    ) {
        Map<String, Object> normalized = new LinkedHashMap<>(quizRequest);
        Map<String, Object> payload = job.requestPayload() == null ? Map.of() : job.requestPayload();
        String subjectId = firstText(
                payload.get("subject_id"),
                payload.get("notebook_id"),
                normalized.get("subject_id"),
                normalized.get("notebook_id"),
                "data-structure"
        );
        if (!subjectId.isBlank()) {
            normalized.put("subject_id", subjectId);
            normalized.put("notebook_id", subjectId);
        }
        return normalized;
    }

    private List<Contracts.AiQuizItem> normalizedPracticeQuizItems(
            ChatAsyncJob job,
            List<Contracts.AiQuizItem> quizItems
    ) {
        if (quizItems == null || quizItems.isEmpty()) {
            return List.of();
        }
        Map<String, Object> payload = job.requestPayload() == null ? Map.of() : job.requestPayload();
        String defaultSubjectId = firstText(payload.get("subject_id"), payload.get("notebook_id"));
        return quizItems.stream()
                .map(item -> normalizedPracticeQuizItem(item, defaultSubjectId))
                .toList();
    }

    private Contracts.AiQuizItem normalizedPracticeQuizItem(Contracts.AiQuizItem item, String defaultSubjectId) {
        String subjectId = firstText(defaultSubjectId, item.subjectId(), item.notebookId(), "data-structure");
        Contracts.AiQuizItem normalized = new Contracts.AiQuizItem(
                item.chapterId(),
                item.conceptId(),
                item.conceptMappingStatus(),
                item.conceptName(),
                item.correctOption(),
                item.difficulty(),
                item.explanation(),
                item.hint(),
                item.knowledgePoint(),
                subjectId,
                item.optionRationales(),
                item.options(),
                item.question(),
                item.questionId(),
                "QuestionGenerationGraph",
                item.sourceSessionId(),
                "ai_worker",
                item.sourceYear(),
                subjectId,
                item.tags(),
                item.topicId()
        );
        item.additionalProperties().forEach(normalized::putAdditionalProperty);
        return normalized;
    }

    private List<Map<String, Object>> quizItemPayloads(List<Contracts.AiQuizItem> quizItems) {
        if (quizItems == null || quizItems.isEmpty()) {
            return List.of();
        }
        return quizItems.stream()
                .map(this::quizItemPayload)
                .toList();
    }

    private Map<String, Object> quizItemPayload(Contracts.AiQuizItem item) {
        if (item == null) {
            return Map.of();
        }
        Map<String, Object> payload = new LinkedHashMap<>(item.additionalProperties());
        putIfPresent(payload, "chapter_id", item.chapterId());
        putIfPresent(payload, "concept_id", item.conceptId());
        putIfPresent(payload, "concept_mapping_status", item.conceptMappingStatus());
        putIfPresent(payload, "concept_name", item.conceptName());
        putIfPresent(payload, "correct_option", item.correctOption());
        putIfPresent(payload, "difficulty", item.difficulty());
        putIfPresent(payload, "explanation", item.explanation());
        putIfPresent(payload, "hint", item.hint());
        putIfPresent(payload, "knowledge_point", item.knowledgePoint());
        putIfPresent(payload, "notebook_id", item.notebookId());
        putIfPresent(payload, "option_rationales", item.optionRationales());
        putIfPresent(payload, "options", quizOptionPayloads(item.options()));
        putIfPresent(payload, "question", item.question());
        putIfPresent(payload, "question_id", item.questionId());
        putIfPresent(payload, "source_name", item.sourceName());
        putIfPresent(payload, "source_session_id", item.sourceSessionId());
        putIfPresent(payload, "source_type", item.sourceType());
        putIfPresent(payload, "source_year", item.sourceYear());
        putIfPresent(payload, "subject_id", item.subjectId());
        putIfPresent(payload, "tags", item.tags());
        putIfPresent(payload, "topic_id", item.topicId());
        return payload;
    }

    private List<Map<String, Object>> quizOptionPayloads(List<Contracts.AiQuizOption> options) {
        if (options == null || options.isEmpty()) {
            return List.of();
        }
        return options.stream()
                .map(this::quizOptionPayload)
                .toList();
    }

    private Map<String, Object> quizOptionPayload(Contracts.AiQuizOption option) {
        Map<String, Object> payload = new LinkedHashMap<>(option.additionalProperties());
        putIfPresent(payload, "key", option.key());
        putIfPresent(payload, "text", option.text());
        return payload;
    }

    private void putIfPresent(Map<String, Object> target, String key, Object value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    private Map<String, Object> toolInvocationTrace(
            Contracts.AiTaskResult result,
            Map<String, Object> finalResponse
    ) {
        if (result.toolInvocationTrace() != null && !result.toolInvocationTrace().isEmpty()) {
            return result.toolInvocationTrace();
        }
        return mapValue(finalResponse, "tool_invocation_trace");
    }

    private String defaultQuestionTypeForJob(ChatAsyncJob job) {
        Map<String, Object> payload = job.requestPayload() == null ? Map.of() : job.requestPayload();
        String payloadQuestionType = stringValue(payload, "question_type", "").trim();
        if (!payloadQuestionType.isBlank() && Contracts.ChatResponseQuestionTypes.ALL.contains(payloadQuestionType)) {
            return payloadQuestionType;
        }
        if (practiceGenerationJob(job)) {
            return Contracts.ChatResponseQuestionTypes.PRACTICE_GENERATION;
        }
        if (masteryEvaluationJob(job)) {
            return Contracts.ChatResponseQuestionTypes.MASTERY_EVALUATION;
        }
        return Contracts.ChatResponseQuestionTypes.CONCEPT;
    }

    private String defaultRouteForJob(ChatAsyncJob job) {
        if (practiceGenerationJob(job)) {
            return Contracts.ChatResponseRoutes.PRACTICE;
        }
        if (masteryEvaluationJob(job)) {
            return Contracts.ChatResponseRoutes.MASTERY;
        }
        return Contracts.ChatResponseRoutes.EXPLAIN;
    }

    private Map<String, Object> invalidResultStatusError(ChatAsyncJob job, String status) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", "ai_result_contract_violation");
        error.put("error", "AI result status must be completed or failed.");
        error.put("reason", "ai_result_status_violation");
        error.put("retryable", false);
        error.put("request_id", job.requestId());
        error.put("task_id", job.jobId());
        error.put("job_id", job.jobId());
        error.put("status", stringValue(status));
        return error;
    }

    private Map<String, Object> workerFailureError(ChatAsyncJob job, Contracts.AiTaskResult result) {
        Map<String, Object> error = new LinkedHashMap<>();
        if (result.error() != null) {
            error.putAll(result.error());
        }
        String reason = firstText(
                error.get("reason"),
                error.get("code"),
                error.get("error_type"),
                error.get("streaming_degraded_reason"),
                "ai_worker_failed"
        );
        String code = firstText(error.get("code"), reason);
        error.put("code", code);
        error.put("reason", reason);
        error.put("error", firstText(error.get("error"), error.get("message"), "AI Worker failed to complete this task."));
        error.put("request_id", firstText(error.get("request_id"), job.requestId()));
        error.put("task_id", firstText(error.get("task_id"), job.jobId()));
        error.put("job_id", firstText(error.get("job_id"), job.jobId()));
        Boolean retryable = booleanValue(error, "retryable");
        error.put("retryable", retryable == null ? retryableWorkerFailure(code, reason) : retryable);
        return error;
    }

    private boolean retryableWorkerFailure(String code, String reason) {
        Set<String> retryableReasons = Set.of("timeout", "model_unavailable", "workflow_error");
        return retryableReasons.contains(stringValue(code).trim().toLowerCase(Locale.ROOT))
                || retryableReasons.contains(stringValue(reason).trim().toLowerCase(Locale.ROOT));
    }

    private boolean completed(Contracts.AiTaskResult result) {
        return result != null && Contracts.AiTaskResultStatuses.COMPLETED.equals(result.status());
    }

    private boolean failed(Contracts.AiTaskResult result) {
        return result != null && Contracts.AiTaskResultStatuses.FAILED.equals(result.status());
    }

    private String stringValue(Object value) {
        return String.valueOf(value == null ? "" : value);
    }

    private String firstText(Object... values) {
        for (Object value : values) {
            String text = stringValue(value).trim();
            if (!text.isBlank()) {
                return text;
            }
        }
        return "";
    }

    private String stringValue(Map<String, Object> source, String key, String fallback) {
        Object value = source.get(key);
        return value == null ? fallback : String.valueOf(value);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> mapValue(Map<String, Object> source, String key) {
        Object value = source.get(key);
        return value instanceof Map<?, ?> ? (Map<String, Object>) value : Map.of();
    }

    private Boolean booleanValue(Map<String, Object> source, String key) {
        Object value = source.get(key);
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof Number number) {
            return number.doubleValue() != 0.0d;
        }
        if (value instanceof String text) {
            return switch (text.trim().toLowerCase(Locale.ROOT)) {
                case "true", "1", "yes", "y", "on", "correct" -> true;
                case "false", "0", "no", "n", "off", "incorrect", "" -> false;
                default -> null;
            };
        }
        return null;
    }

    private Boolean booleanValue(Map<String, Object> source, String key, Boolean fallback) {
        Boolean value = booleanValue(source, key);
        return value == null ? fallback : value;
    }

    private Integer integerValue(Map<String, Object> source, String key, Integer fallback) {
        Object value = source.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Integer.parseInt(text);
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private Integer metricsValue(Contracts.AiTaskResult result, String key) {
        Map<String, Object> metrics = result.metrics() == null ? Map.of() : result.metrics();
        return integerValue(metrics, key, null);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> listValue(Map<String, Object> source, String key) {
        Object value = source.get(key);
        if (!(value instanceof List<?> items)) {
            return List.of();
        }
        List<Map<String, Object>> maps = new ArrayList<>();
        for (Object item : items) {
            if (item instanceof Map<?, ?> map) {
                maps.add((Map<String, Object>) map);
            }
        }
        return List.copyOf(maps);
    }

    private enum ResultChannel {
        QA(Contracts.AiTaskChannels.QA_RESULT.routingKey()),
        PRACTICE_GENERATION(Contracts.AiTaskChannels.PRACTICE_GENERATE_RESULT.routingKey()),
        MASTERY_EVALUATION(Contracts.AiTaskChannels.MASTERY_EVALUATE_RESULT.routingKey());

        private final String routingKey;

        ResultChannel(String routingKey) {
            this.routingKey = routingKey;
        }
    }
}
