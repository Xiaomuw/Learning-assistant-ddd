package com.learningassistant.conversation.application;

import com.learningassistant.contracts.ai.AiTaskCommand;
import com.learningassistant.contracts.ai.AiTaskType;
import com.learningassistant.contracts.ai.SourcePolicy;
import com.learningassistant.contracts.chat.ChatJobResponse;
import com.learningassistant.contracts.chat.ChatRequest;
import com.learningassistant.contracts.chat.ChatResponse;
import com.learningassistant.contracts.chat.MemoryPayload;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.conversation.domain.BoundaryRoute;
import com.learningassistant.conversation.domain.ChatAsyncJob;
import com.learningassistant.conversation.domain.ChatJobCreateResult;
import com.learningassistant.conversation.domain.ChatJobRepository;
import com.learningassistant.conversation.domain.ChatJobStatus;
import com.learningassistant.conversation.domain.RouteDecision;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ChatApplicationService {
    private final DecisionBoundaryService decisionBoundaryService;
    private final ChatJobRepository chatJobRepository;
    private final ChatJobIdFactory jobIdFactory;
    private final AiTaskPublisher aiTaskPublisher;
    private final KnowledgeRetrievalProvider knowledgeRetrievalProvider;
    private final ModelSelectionProvider modelSelectionProvider;
    private final ChatApplicationProperties properties;
    private final Clock clock;

    public ChatApplicationService(
            DecisionBoundaryService decisionBoundaryService,
            ChatJobRepository chatJobRepository,
            ChatJobIdFactory jobIdFactory,
            AiTaskPublisher aiTaskPublisher,
            KnowledgeRetrievalProvider knowledgeRetrievalProvider,
            ModelSelectionProvider modelSelectionProvider,
            ChatApplicationProperties properties
    ) {
        this.decisionBoundaryService = decisionBoundaryService;
        this.chatJobRepository = chatJobRepository;
        this.jobIdFactory = jobIdFactory;
        this.aiTaskPublisher = aiTaskPublisher;
        this.knowledgeRetrievalProvider = knowledgeRetrievalProvider;
        this.modelSelectionProvider = modelSelectionProvider;
        this.properties = properties;
        this.clock = Clock.systemUTC();
    }

    public ChatResponse chatSync(ChatRequest request, String requestId, SourcePolicy sourcePolicy) {
        String jobId = jobIdFactory.create(request.userId(), requestId, request.clientRequestId());
        ChatAsyncJob existingClientRequestJob = existingClientRequestJob(request, jobId);
        if (existingClientRequestJob != null) {
            return chatResponseForExistingJob(existingClientRequestJob);
        }

        RouteDecision decision = decisionBoundaryService.decide(request, sourcePolicy);
        if (decision.route() == BoundaryRoute.SIMPLE_FACT) {
            String answer = decisionBoundaryService.directSimpleFactAnswer(request.question());
            ChatResponse response = ChatResponse.completedDirect(
                    request,
                    requestId,
                    decision.questionType(),
                    Contracts.ChatResponseRoutes.FAST,
                    answer,
                    explanation("简单事实", answer, List.of("该问题可由确定性规则直接回答。")),
                    currentTrace(decision)
            );
            return completedDirectResponse(request, requestId, jobId, decision, response);
        }
        if (decision.route() == BoundaryRoute.META_TOOL_USAGE) {
            Map<String, Object> trace = latestTraceForMetaRequest(request);
            String answer = metaToolUsageAnswer(trace);
            ChatResponse response = ChatResponse.completedDirect(
                    request,
                    requestId,
                    decision.questionType(),
                    Contracts.ChatResponseRoutes.META,
                    answer,
                    explanation("工具使用记录", answer, List.of("只读取上一轮工具 trace，不注入普通 QA 上下文。")),
                    trace
            );
            return completedDirectResponse(request, requestId, jobId, decision, response);
        }
        if (decision.route() == BoundaryRoute.REALTIME_OR_FRESH && !decision.allowWeb()) {
            String answer = "这是实时/新鲜度问题，但本轮没有启用联网搜索，因此我不能声称最新信息。请开启联网后重试。";
            ChatResponse response = ChatResponse.completedDirect(
                    request,
                    requestId,
                    decision.questionType(),
                    Contracts.ChatResponseRoutes.LIMITED,
                    answer,
                    explanation("需要联网确认", answer, List.of("未启用 allow_web，本轮不会调用 web search。")),
                    currentTrace(decision)
            );
            return completedDirectResponse(request, requestId, jobId, decision, response);
        }

        ChatAsyncJob existing = chatJobRepository.findByJobId(jobId).orElse(null);
        if (existing != null) {
            return chatResponseForExistingJob(requireSameUser(existing, request.userId()));
        }
        ModelSelection modelSelection = modelSelectionProvider.selectForUser(request.userId());
        KnowledgeRetrievalProvider.RetrievalContext retrievalContext = retrievalContextFor(request, decision);
        Map<String, Object> payload = requestPayload(request, decision, modelSelection, retrievalContext);
        ChatJobCreateResult createResult = chatJobRepository.createIfAbsent(
                ChatAsyncJob.pending(
                        jobId,
                        request,
                        requestId,
                        payload,
                        Instant.now(clock).plusSeconds(properties.jobTtlSeconds())
                )
        );
        ChatAsyncJob existingOrCreated = createResult.job();
        if (!createResult.created()) {
            return chatResponseForExistingJob(requireSameUser(existingOrCreated, request.userId()));
        }
        try {
            aiTaskPublisher.publish(commandFor(jobId, request, requestId, decision, modelSelection, payload, retrievalContext));
        } catch (RuntimeException exc) {
            Map<String, Object> error = markAiTaskPublishFailed(existingOrCreated, exc);
            return failedResponse(request, existingOrCreated.requestId(), existingOrCreated.jobId(), error, decision);
        }
        return awaitInlineJobResult(request, decision, existingOrCreated);
    }

    @Transactional
    public ChatJobResponse getJob(String userId, String jobId) {
        ChatAsyncJob job = chatJobRepository.findByUserIdAndJobId(userId, jobId)
                .orElseThrow(() -> new ChatJobNotFoundException(jobId));
        return jobResponseForExistingJob(job);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getLatestTrace(String userId, String sessionId) {
        String normalizedUserId = requireText(userId, "user_id");
        String normalizedSessionId = requireText(sessionId, "session_id");
        Map<String, Object> trace = chatJobRepository.findLatestToolTrace(normalizedUserId, normalizedSessionId).orElse(Map.of());
        return traceEnvelope(normalizedUserId, normalizedSessionId, trace);
    }

    @Transactional(readOnly = true)
    public List<ChatSessionView> listSessions(String userId) {
        Map<String, ChatSessionView> sessions = new LinkedHashMap<>();
        for (ChatAsyncJob job : chatJobRepository.findRecentByUserId(userId, 100)) {
            sessions.putIfAbsent(job.sessionId(), toSessionView(job));
        }
        return List.copyOf(sessions.values());
    }

    @Transactional
    public DeleteSessionResult deleteSession(String userId, String sessionId) {
        long deleted = chatJobRepository.deleteByUserIdAndSessionId(userId, sessionId);
        return new DeleteSessionResult(deleted > 0 ? "已删除会话" : "会话不存在或已删除", deleted);
    }

    @Transactional
    public ChatJobResponse startMasteryEvaluation(MasteryEvaluationCommand command, String requestId) {
        String userId = requireText(command.userId(), "user_id");
        String sessionId = defaultText(command.sessionId(), "mastery-" + userId);
        String notebookId = defaultText(command.notebookId(), "data-structure");
        String question = defaultText(command.question(), "评估学习掌握度");
        String scopedClientRequestId = scopedClientRequestId("mastery-evaluation", command.clientRequestId());
        ChatRequest syntheticRequest = new ChatRequest(
                userId,
                sessionId,
                question,
                notebookId,
                false,
                false,
                scopedClientRequestId
        );
        String jobId = jobIdFactory.createScoped("mastery-evaluation", userId, requestId, scopedClientRequestId);
        ChatAsyncJob existing = chatJobRepository.findByJobId(jobId).orElse(null);
        if (existing != null) {
            return jobResponseForExistingJob(requireSameUser(existing, userId));
        }
        ModelSelection modelSelection = modelSelectionProvider.selectForUser(userId);
        Map<String, Object> payload = masteryEvaluationPayload(
                command,
                syntheticRequest,
                modelSelection,
                command.clientRequestId()
        );
        ChatJobCreateResult createResult = chatJobRepository.createIfAbsent(
                ChatAsyncJob.pending(
                        jobId,
                        syntheticRequest,
                        requestId,
                        payload,
                        Instant.now(clock).plusSeconds(properties.jobTtlSeconds())
                )
        );
        ChatAsyncJob job = createResult.job();
        if (!createResult.created()) {
            return jobResponseForExistingJob(requireSameUser(job, userId));
        }
        try {
            aiTaskPublisher.publish(masteryEvaluationAiCommand(job, syntheticRequest, modelSelection, payload));
        } catch (RuntimeException exc) {
            Map<String, Object> error = markAiTaskPublishFailed(job, exc);
            return new ChatJobResponse(
                    ChatJobStatus.FAILED.wireValue(),
                    job.jobId(),
                    job.requestId(),
                    null,
                    error,
                    errorRetryable(error, true),
                    properties.pollRetryAfterMs()
            );
        }
        return new ChatJobResponse(ChatJobStatus.PENDING.wireValue(), job.jobId(), job.requestId(), null, null, true, properties.pollRetryAfterMs());
    }

    private ChatResponse chatResponseForExistingJob(ChatRequest request, RouteDecision decision, ChatAsyncJob job) {
        String effectiveRequestId = job.requestId();
        if (isExpiredPending(job)) {
            Map<String, Object> error = expirePendingJob(job);
            return failedResponse(request, effectiveRequestId, job.jobId(), error, decision);
        }
        if (job.status() == ChatJobStatus.COMPLETED && job.result() != null) {
            return job.result();
        }
        if (job.status() == ChatJobStatus.FAILED) {
            return failedResponse(request, effectiveRequestId, job.jobId(), normalizedFailureError(job, job.error()), decision);
        }
        return pendingResponse(request, effectiveRequestId, job.jobId(), decision);
    }

    private ChatResponse chatResponseForExistingJob(ChatAsyncJob job) {
        return chatResponseForExistingJob(requestFromJobPayload(job), decisionFromJobPayload(job), job);
    }

    private ChatResponse completedDirectResponse(
            ChatRequest request,
            String requestId,
            String jobId,
            RouteDecision decision,
            ChatResponse response
    ) {
        if (stringValue(request.clientRequestId()).isBlank()) {
            return response;
        }
        ChatJobCreateResult createResult = chatJobRepository.createIfAbsent(ChatAsyncJob.pending(
                jobId,
                request,
                requestId,
                directRequestPayload(request, decision),
                Instant.now(clock).plusSeconds(properties.jobTtlSeconds())
        ));
        ChatAsyncJob job = createResult.job();
        if (!createResult.created()) {
            return chatResponseForExistingJob(requireSameUser(job, request.userId()));
        }
        if (!chatJobRepository.markCompleted(jobId, response)) {
            return chatJobRepository.findByJobId(jobId)
                    .map(existing -> chatResponseForExistingJob(requireSameUser(existing, request.userId())))
                    .orElse(response);
        }
        return response;
    }

    private ChatAsyncJob existingClientRequestJob(ChatRequest request, String jobId) {
        if (stringValue(request.clientRequestId()).isBlank()) {
            return null;
        }
        ChatAsyncJob existing = chatJobRepository.findByJobId(jobId).orElse(null);
        return existing == null ? null : requireSameUser(existing, request.userId());
    }

    private ChatRequest requestFromJobPayload(ChatAsyncJob job) {
        Map<String, Object> payload = job.requestPayload() == null ? Map.of() : job.requestPayload();
        String subjectId = stringValue(payload.get("subject_id"));
        if (subjectId.isBlank()) {
            subjectId = stringValue(payload.get("notebook_id"));
        }
        if (subjectId.isBlank()) {
            subjectId = "data-structure";
        }
        String question = stringValue(payload.get("question"));
        if (question.isBlank()) {
            question = "后台聊天任务";
        }
        return new ChatRequest(
                job.userId(),
                job.sessionId(),
                question,
                subjectId,
                false,
                booleanValue(payload, "allow_web"),
                job.clientRequestId()
        );
    }

    private RouteDecision decisionFromJobPayload(ChatAsyncJob job) {
        Map<String, Object> payload = job.requestPayload() == null ? Map.of() : job.requestPayload();
        BoundaryRoute route = boundaryRoute(firstText(payload.get("route"), job.route()));
        boolean allowWeb = booleanValue(payload, "allow_web");
        return new RouteDecision(
                route,
                aiTaskTypeForRoute(route),
                false,
                allowWeb,
                SourcePolicy.fromWireValue(stringValue(payload.get("source_policy"))),
                defaultQuestionType(route, stringValue(payload.get("question_type"))),
                defaultText(stringValue(payload.get("reason")), "idempotent_client_request_id_replay")
        );
    }

    private BoundaryRoute boundaryRoute(String value) {
        if (!value.isBlank()) {
            try {
                return BoundaryRoute.valueOf(value);
            } catch (IllegalArgumentException ignored) {
                return BoundaryRoute.QA_GRAPH;
            }
        }
        return BoundaryRoute.QA_GRAPH;
    }

    private AiTaskType aiTaskTypeForRoute(BoundaryRoute route) {
        if (route == BoundaryRoute.PRACTICE_GENERATION) {
            return AiTaskType.PRACTICE_GENERATION;
        }
        if (route == BoundaryRoute.SIMPLE_FACT || route == BoundaryRoute.META_TOOL_USAGE) {
            return null;
        }
        return AiTaskType.QA;
    }

    private String defaultQuestionType(BoundaryRoute route, String value) {
        if (!value.isBlank()) {
            return value;
        }
        return switch (route) {
            case PRACTICE_GENERATION -> Contracts.ChatResponseQuestionTypes.PRACTICE_GENERATION;
            case META_TOOL_USAGE -> Contracts.ChatResponseQuestionTypes.META_TOOL_USAGE;
            case SIMPLE_FACT -> Contracts.ChatResponseQuestionTypes.SIMPLE_FACT;
            case REALTIME_OR_FRESH -> Contracts.ChatResponseQuestionTypes.REALTIME_OR_FRESH;
            case QA_GRAPH -> Contracts.ChatResponseQuestionTypes.CONCEPT;
        };
    }

    private ChatJobResponse jobResponseForExistingJob(ChatAsyncJob job) {
        if (isExpiredPending(job)) {
            Map<String, Object> error = expirePendingJob(job);
            return new ChatJobResponse(
                    ChatJobStatus.FAILED.wireValue(),
                    job.jobId(),
                    job.requestId(),
                    null,
                    error,
                    false,
                    properties.pollRetryAfterMs()
            );
        }
        if (job.status() == ChatJobStatus.COMPLETED) {
            return new ChatJobResponse(
                    job.status().wireValue(),
                    job.jobId(),
                    job.requestId(),
                    job.result(),
                    null,
                    false,
                    properties.pollRetryAfterMs()
            );
        }
        if (job.status() == ChatJobStatus.FAILED) {
            Map<String, Object> error = normalizedFailureError(job, job.error());
            return new ChatJobResponse(
                    job.status().wireValue(),
                    job.jobId(),
                    job.requestId(),
                    null,
                    error,
                    errorRetryable(error, false),
                    properties.pollRetryAfterMs()
            );
        }
        return new ChatJobResponse(
                ChatJobStatus.PENDING.wireValue(),
                job.jobId(),
                job.requestId(),
                null,
                null,
                true,
                properties.pollRetryAfterMs()
        );
    }

    private ChatAsyncJob requireSameUser(ChatAsyncJob job, String userId) {
        if (!job.userId().equals(userId)) {
            throw new ChatJobNotFoundException(job.jobId());
        }
        return job;
    }

    private Map<String, Object> markAiTaskPublishFailed(ChatAsyncJob job, RuntimeException exc) {
        Map<String, Object> error = aiTaskPublishFailureError(job.jobId(), job.requestId(), exc);
        chatJobRepository.markFailed(job.jobId(), error);
        return error;
    }

    private Map<String, Object> aiTaskPublishFailureError(String jobId, String requestId, RuntimeException exc) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", "ai_task_publish_failed");
        error.put("reason", "rabbitmq_publish_failed");
        error.put("error", "暂时无法把任务发送给 AI Worker，请稍后重试。");
        error.put("retryable", true);
        error.put("request_id", requestId);
        error.put("task_id", jobId);
        error.put("job_id", jobId);
        error.put("exception", exc.getClass().getSimpleName());
        return error;
    }

    private Map<String, Object> normalizedFailureError(ChatAsyncJob job, Map<String, Object> source) {
        Map<String, Object> error = new LinkedHashMap<>();
        if (source != null) {
            error.putAll(source);
        }
        String reason = firstText(
                error.get("reason"),
                error.get("code"),
                error.get("error_type"),
                error.get("streaming_degraded_reason"),
                job.errorCode(),
                "chat_job_failed"
        );
        String code = firstText(error.get("code"), reason);
        error.put("code", code);
        error.put("reason", reason);
        error.put("error", firstText(error.get("error"), error.get("message"), job.errorMessage(), "聊天任务失败。"));
        error.put("request_id", firstText(error.get("request_id"), job.requestId()));
        error.put("task_id", firstText(error.get("task_id"), job.jobId()));
        error.put("job_id", firstText(error.get("job_id"), job.jobId()));
        Boolean retryable = booleanObject(error.get("retryable"));
        error.put("retryable", retryable == null ? retryableFailure(code, reason) : retryable);
        return error;
    }

    private boolean retryableFailure(String code, String reason) {
        String normalizedCode = stringValue(code).toLowerCase(Locale.ROOT);
        String normalizedReason = stringValue(reason).toLowerCase(Locale.ROOT);
        return List.of("timeout", "model_unavailable", "workflow_error", "ai_task_publish_failed", "rabbitmq_publish_failed")
                .contains(normalizedCode)
                || List.of("timeout", "model_unavailable", "workflow_error", "ai_task_publish_failed", "rabbitmq_publish_failed")
                .contains(normalizedReason);
    }

    private AiTaskCommand commandFor(
            String jobId,
            ChatRequest request,
            String requestId,
            RouteDecision decision,
            ModelSelection modelSelection,
            Map<String, Object> payload,
            KnowledgeRetrievalProvider.RetrievalContext retrievalContext
    ) {
        return new AiTaskCommand(
                jobId,
                requestId,
                request.clientRequestId(),
                request.userId(),
                request.sessionId(),
                request.notebookId(),
                decision.targetTaskType(),
                decision.sourcePolicy(),
                decision.allowWeb(),
                request.question(),
                modelSelection.chatModel(),
                payload,
                properties.aiTaskDeadlineMs(),
                Map.of(
                        "request_id", requestId,
                        "route", decision.route().name(),
                        "reason", decision.reason(),
                        "chat_model", modelSelection.chatModel(),
                        "model_selection_source", modelSelection.source(),
                        "internal_evidence_count", retrievalContext.chunks().size()
                )
        );
    }

    private Map<String, Object> requestPayload(
            ChatRequest request,
            RouteDecision decision,
            ModelSelection modelSelection,
            KnowledgeRetrievalProvider.RetrievalContext retrievalContext
    ) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("user_id", request.userId());
        payload.put("session_id", request.sessionId());
        payload.put("subject_id", request.notebookId());
        payload.put("question", request.question());
        payload.put("client_request_id", request.clientRequestId() == null ? "" : request.clientRequestId());
        payload.put("allow_web", decision.allowWeb());
        payload.put("source_policy", decision.sourcePolicy().wireValue());
        payload.put("question_type", decision.questionType());
        payload.put("route", decision.route().name());
        payload.put("chat_model", modelSelection.chatModel());
        payload.put("model_selection_source", modelSelection.source());
        payload.put("model_selection", modelSelection.metadata());
        payload.put("retrieval_context", retrievalContext.toPayload());
        payload.put("internal_evidence", retrievalContext.chunks().stream()
                .map(KnowledgeRetrievalProvider.EvidenceChunk::toPayload)
                .toList());
        payload.put("internal_evidence_count", retrievalContext.chunks().size());
        return payload;
    }

    private Map<String, Object> directRequestPayload(ChatRequest request, RouteDecision decision) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("user_id", request.userId());
        payload.put("session_id", request.sessionId());
        payload.put("subject_id", request.notebookId());
        payload.put("question", request.question());
        payload.put("client_request_id", request.clientRequestId() == null ? "" : request.clientRequestId());
        payload.put("allow_web", decision.allowWeb());
        payload.put("source_policy", decision.sourcePolicy().wireValue());
        payload.put("question_type", decision.questionType());
        payload.put("route", decision.route().name());
        payload.put("execution_mode", "direct_answer");
        payload.put("internal_evidence_count", 0);
        return payload;
    }

    private Map<String, Object> masteryEvaluationPayload(
            MasteryEvaluationCommand command,
            ChatRequest request,
            ModelSelection modelSelection,
            String originalClientRequestId
    ) {
        Map<String, Object> payload = new LinkedHashMap<>();
        if (command.payload() != null) {
            payload.putAll(command.payload());
        }
        payload.put("user_id", request.userId());
        payload.put("session_id", request.sessionId());
        payload.put("subject_id", request.notebookId());
        payload.put("notebook_id", request.notebookId());
        payload.put("question", request.question());
        payload.put("task_type", AiTaskType.MASTERY_EVALUATION.wireValue());
        payload.put("route", "MASTERY_EVALUATION");
        payload.put("source_policy", SourcePolicy.NOTEBOOK_ONLY.wireValue());
        payload.put("allow_web", false);
        payload.put("client_request_id", originalClientRequestId == null ? "" : originalClientRequestId);
        payload.put("chat_model", modelSelection.chatModel());
        payload.put("model_selection_source", modelSelection.source());
        payload.put("model_selection", modelSelection.metadata());
        return payload;
    }

    private AiTaskCommand masteryEvaluationAiCommand(
            ChatAsyncJob job,
            ChatRequest request,
            ModelSelection modelSelection,
            Map<String, Object> payload
    ) {
        return new AiTaskCommand(
                job.jobId(),
                job.requestId(),
                request.clientRequestId(),
                request.userId(),
                request.sessionId(),
                request.notebookId(),
                AiTaskType.MASTERY_EVALUATION,
                SourcePolicy.NOTEBOOK_ONLY,
                false,
                request.question(),
                modelSelection.chatModel(),
                payload,
                properties.aiTaskDeadlineMs(),
                Map.of(
                        "request_id", job.requestId(),
                        "route", "MASTERY_EVALUATION",
                        "reason", "internal_mastery_evaluation_trigger",
                        "chat_model", modelSelection.chatModel(),
                        "model_selection_source", modelSelection.source()
                )
        );
    }

    private KnowledgeRetrievalProvider.RetrievalContext retrievalContextFor(ChatRequest request, RouteDecision decision) {
        if (decision.targetTaskType() != AiTaskType.QA) {
            return KnowledgeRetrievalProvider.RetrievalContext.empty(request.notebookId());
        }
        return knowledgeRetrievalProvider.retrieve(request.userId(), request.notebookId(), request.question(), 5);
    }

    private ChatResponse awaitInlineJobResult(ChatRequest request, RouteDecision decision, ChatAsyncJob job) {
        long budgetMs = properties.inlineBudgetSeconds() * 1000L;
        if (budgetMs <= 0) {
            return pendingResponse(request, job.requestId(), job.jobId(), decision);
        }
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs);
        while (true) {
            ChatAsyncJob latest = chatJobRepository.findByJobId(job.jobId()).orElse(job);
            if (latest.status() != ChatJobStatus.PENDING || isExpiredPending(latest)) {
                return chatResponseForExistingJob(request, decision, requireSameUser(latest, request.userId()));
            }
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0) {
                return pendingResponse(request, latest.requestId(), latest.jobId(), decision);
            }
            long sleepMs = Math.min(100L, Math.max(10L, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
            try {
                Thread.sleep(sleepMs);
            } catch (InterruptedException exc) {
                Thread.currentThread().interrupt();
                return pendingResponse(request, latest.requestId(), latest.jobId(), decision);
            }
        }
    }

    private ChatResponse pendingResponse(ChatRequest request, String requestId, String jobId, RouteDecision decision) {
        return new ChatResponse(
                request.sessionId(),
                decision.questionType(),
                publicRoute(decision),
                "我正在整理答案，稍等一下就好。",
                explanation(
                        "正在整理答案",
                        "本轮已转入后台 AI Worker 处理。",
                        List.of("Java conversation-service 已持久化 job。", "Python AI Worker 会通过 RabbitMQ 返回结果。", "客户端按 retry_after_ms 轮询。")
                ),
                List.of(),
                null,
                null,
                MemoryPayload.empty(),
                Contracts.ChatResponseStatuses.PENDING,
                jobId,
                requestId,
                properties.pollRetryAfterMs(),
                true,
                List.of(),
                List.of(),
                currentTrace(decision),
                decision.allowWeb(),
                false,
                null,
                List.of(Map.of(
                        "stage", "mobile_sync_delivery",
                        "final_response_status", Contracts.ChatResponseStatuses.PENDING,
                        "job_id", jobId
                )),
                "async_ai_worker",
                null,
                decision.sourcePolicy().wireValue(),
                null,
                null,
                null,
                false,
                null,
                List.of(),
                null,
                "sync",
                0,
                "chat_async_job_pending",
                false
        );
    }

    private String publicRoute(RouteDecision decision) {
        return decision.route() == BoundaryRoute.PRACTICE_GENERATION
                ? Contracts.ChatResponseRoutes.PRACTICE
                : Contracts.ChatResponseRoutes.EXPLAIN;
    }

    private ChatResponse failedResponse(
            ChatRequest request,
            String requestId,
            String jobId,
            Map<String, Object> error,
            RouteDecision decision
    ) {
        Map<String, Object> errorMap = error == null ? Map.of() : error;
        String errorMessage = errorText(errorMap, "error", errorText(errorMap, "message", "聊天任务失败。"));
        String errorReason = errorReason(errorMap, "chat_response_failed");
        return new ChatResponse(
                request.sessionId(),
                decision.questionType(),
                publicRoute(decision),
                errorMessage,
                explanation("任务失败", "后台任务已失败。", List.of("请稍后重试。")),
                List.of(),
                null,
                null,
                MemoryPayload.empty(),
                Contracts.ChatResponseStatuses.FAILED,
                jobId,
                requestId,
                properties.pollRetryAfterMs(),
                errorRetryable(errorMap, false),
                List.of(),
                List.of(),
                Map.of(),
                false,
                false,
                null,
                List.of(),
                "async_ai_worker",
                null,
                decision.sourcePolicy().wireValue(),
                null,
                null,
                null,
                false,
                null,
                List.of(),
                null,
                "sync",
                0,
                errorReason,
                true
        );
    }

    private ChatResponse responseWithJob(ChatResponse response, String jobId, String requestId) {
        return new ChatResponse(
                response.sessionId(),
                response.questionType(),
                response.route(),
                response.finalAnswer(),
                response.explanation(),
                response.quizItems(),
                response.quizRequest(),
                response.quizClarification(),
                response.memory(),
                response.status(),
                jobId,
                requestId,
                response.retryAfterMs(),
                response.retryable(),
                response.toolCalls(),
                response.externalToolCalls(),
                response.toolInvocationTrace(),
                response.webSearchAttempted(),
                response.webSearchUsed(),
                response.webSearchError(),
                response.traceRecords(),
                response.executionMode(),
                response.reasoningSummary(),
                response.sourceUsage(),
                response.selectedModelProfile(),
                response.primaryModelId(),
                response.fallbackModelId(),
                response.fallbackUsed(),
                response.fallbackReason(),
                response.modelAttempts(),
                response.modelLatencyMs(),
                response.streamingMode(),
                response.streamingTokenCount(),
                response.streamingDegradedReason(),
                response.degraded()
        );
    }

    private String errorReason(Map<String, Object> error, String fallback) {
        for (String key : List.of("reason", "code", "error_type", "streaming_degraded_reason")) {
            String value = errorText(error, key, "");
            if (!value.isBlank()) {
                return value;
            }
        }
        return fallback;
    }

    private boolean errorRetryable(Map<String, Object> error, boolean fallback) {
        Boolean value = booleanObject(error.get("retryable"));
        return value == null ? fallback : value;
    }

    private String errorText(Map<String, Object> error, String key, String fallback) {
        Object value = error.get(key);
        String text = String.valueOf(value == null ? "" : value).trim();
        return text.isBlank() ? fallback : text;
    }

    private Map<String, Object> explanation(String topic, String thinking, List<String> steps) {
        return Map.of("topic", topic, "thinking", thinking, "steps", steps, "mistakes", "", "similar", List.of());
    }

    private ChatSessionView toSessionView(ChatAsyncJob job) {
        Map<String, Object> payload = job.requestPayload() == null ? Map.of() : job.requestPayload();
        ChatResponse response = job.result();
        String question = stringValue(payload.get("question"));
        String subjectId = stringValue(payload.getOrDefault("subject_id", payload.getOrDefault("notebook_id", "data-structure")));
        List<Map<String, Object>> messages = sessionMessages(job, question, response);
        return new ChatSessionView(
                job.sessionId(),
                job.userId(),
                subjectId.isBlank() ? "data-structure" : subjectId,
                titleFor(question, job.sessionId()),
                messages,
                response == null || response.quizItems() == null ? List.of() : response.quizItems(),
                sessionMemoryPayload(job, question, response),
                job.createdAt(),
                job.updatedAt()
        );
    }

    private List<Map<String, Object>> sessionMessages(ChatAsyncJob job, String question, ChatResponse response) {
        ArrayList<Map<String, Object>> messages = new ArrayList<>();
        if (!question.isBlank()) {
            messages.add(Map.of(
                    "role", "user",
                    "content", question,
                    "created_at", stringValue(job.createdAt())
            ));
        }
        if (response != null && response.finalAnswer() != null && !response.finalAnswer().isBlank()) {
            messages.add(Map.of(
                    "role", "assistant",
                    "content", response.finalAnswer(),
                    "status", response.status(),
                    "created_at", stringValue(job.updatedAt())
            ));
        }
        return List.copyOf(messages);
    }

    private Map<String, Object> sessionMemoryPayload(ChatAsyncJob job, String question, ChatResponse response) {
        if (response == null) {
            return Map.of();
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("summary_text", defaultText(response.finalAnswer(), question));
        payload.put("active_topic", question);
        payload.put("current_goal", question);
        payload.put("open_loops", List.of());
        payload.put("resolved_points", response.finalAnswer() == null || response.finalAnswer().isBlank()
                ? List.of()
                : List.of(titleFor(response.finalAnswer(), "")));
        payload.put("last_question_type", response.questionType());
        payload.put("last_updated_at", stringValue(job.updatedAt()));
        return payload;
    }

    private String titleFor(String question, String fallback) {
        String title = question.isBlank() ? fallback : question;
        return title.length() > 40 ? title.substring(0, 40) : title;
    }

    private String stringValue(Object value) {
        return String.valueOf(value == null ? "" : value).trim();
    }

    private String requireText(String value, String field) {
        String normalized = stringValue(value);
        if (normalized.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return normalized;
    }

    private String defaultText(String value, String fallback) {
        String normalized = stringValue(value);
        return normalized.isBlank() ? fallback : normalized;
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

    private String scopedClientRequestId(String scope, String clientRequestId) {
        String normalized = stringValue(clientRequestId);
        return normalized.isBlank() ? null : scope + ":" + normalized;
    }

    private Map<String, Object> currentTrace(RouteDecision decision) {
        return Map.of(
                "hasWebSearchTool", true,
                "webSearchEnabled", decision.allowWeb(),
                "toolCallCount", 0,
                "toolCalls", List.of(),
                "didUseWebSearch", false,
                "didUseAnyTool", false
        );
    }

    private Map<String, Object> expiredJobError(ChatAsyncJob job) {
        return Map.of(
                "code", "chat_job_expired",
                "error", "后台聊天任务已过期，请重新发送问题。",
                "reason", "expired",
                "retryable", false,
                "request_id", job.requestId(),
                "task_id", job.jobId(),
                "job_id", job.jobId()
        );
    }

    private boolean isExpiredPending(ChatAsyncJob job) {
        return job.status() == ChatJobStatus.PENDING
                && job.expiresAt() != null
                && job.expiresAt().isBefore(Instant.now(clock));
    }

    private Map<String, Object> expirePendingJob(ChatAsyncJob job) {
        Map<String, Object> error = expiredJobError(job);
        chatJobRepository.markFailed(job.jobId(), error);
        return error;
    }

    private Map<String, Object> latestTraceForMetaRequest(ChatRequest request) {
        return chatJobRepository.findLatestToolTrace(request.userId(), request.sessionId()).orElseGet(() -> Map.of(
                "hasWebSearchTool", true,
                "webSearchEnabled", request.webAllowedByClient(),
                "toolCallCount", 0,
                "toolCalls", List.of(),
                "didUseWebSearch", false,
                "didUseAnyTool", false,
                "traceSource", "no_completed_trace"
        ));
    }

    private String metaToolUsageAnswer(Map<String, Object> trace) {
        boolean usedAnyTool = booleanValue(trace, "didUseAnyTool");
        boolean usedWebSearch = booleanValue(trace, "didUseWebSearch");
        int toolCallCount = intValue(trace, "toolCallCount");
        if (!usedAnyTool && toolCallCount == 0) {
            return "上一轮没有记录到工具调用或联网搜索。";
        }
        if (usedWebSearch) {
            return "上一轮记录到工具调用，其中包含联网搜索。工具调用次数：" + toolCallCount + "。";
        }
        return "上一轮记录到工具调用，但没有使用联网搜索。工具调用次数：" + toolCallCount + "。";
    }

    private Map<String, Object> traceEnvelope(String userId, String sessionId, Map<String, Object> trace) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("user_id", userId);
        envelope.put("session_id", sessionId);
        envelope.put("has_trace", !trace.isEmpty());
        envelope.put("tool_invocation_trace", trace);
        return envelope;
    }

    private boolean booleanValue(Map<String, Object> source, String key) {
        return Boolean.TRUE.equals(booleanObject(source.get(key)));
    }

    private Boolean booleanObject(Object value) {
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

    private int intValue(Map<String, Object> source, String key) {
        Object value = source.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text) {
            try {
                return Integer.parseInt(text);
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    public record DeleteSessionResult(String message, long deletedCount) {
    }

    public String newRequestId(String candidate) {
        return candidate == null || candidate.isBlank() ? UUID.randomUUID().toString().replace("-", "") : candidate;
    }
}
