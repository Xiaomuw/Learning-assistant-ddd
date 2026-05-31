package com.learningassistant.conversation.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.learningassistant.contracts.ai.AiTaskCommand;
import com.learningassistant.contracts.ai.AiTaskType;
import com.learningassistant.contracts.ai.SourcePolicy;
import com.learningassistant.contracts.chat.ChatRequest;
import com.learningassistant.contracts.chat.ChatResponse;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.conversation.domain.ChatAsyncJob;
import com.learningassistant.conversation.domain.ChatJobCreateResult;
import com.learningassistant.conversation.domain.ChatJobRepository;
import com.learningassistant.conversation.domain.ChatJobStatus;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ChatApplicationServiceTest {
    private InMemoryChatJobRepository repository;
    private RecordingAiTaskPublisher publisher;
    private FakeKnowledgeRetrievalProvider knowledgeRetrievalProvider;
    private ChatApplicationService service;

    @BeforeEach
    void setUp() {
        repository = new InMemoryChatJobRepository();
        publisher = new RecordingAiTaskPublisher();
        knowledgeRetrievalProvider = new FakeKnowledgeRetrievalProvider();
        service = newService(publisher, 0);
    }

    private ChatApplicationService newService(AiTaskPublisher aiTaskPublisher, int inlineBudgetSeconds) {
        return new ChatApplicationService(
                new DecisionBoundaryService(),
                repository,
                new ChatJobIdFactory(),
                aiTaskPublisher,
                knowledgeRetrievalProvider,
                userId -> new ModelSelection("deepseek-v4-pro", "test", Map.of("user_id", userId)),
                new ChatApplicationProperties(inlineBudgetSeconds, 75, 60, 120)
        );
    }

    @Test
    void simpleFactCompletesInlineWithoutPublishingAiTask() {
        ChatRequest request = new ChatRequest("u1", "s1", "1+1等于几", "data-structure", false, false, null);

        ChatResponse response = service.chatSync(request, "req-simple", SourcePolicy.OPEN_TOOLS);

        assertThat(response.status()).isEqualTo(Contracts.ChatResponseStatuses.COMPLETED);
        assertThat(response.finalAnswer()).isEqualTo("2");
        assertThat(response.jobId()).isNull();
        assertThat(publisher.commands()).isEmpty();
        assertThat(knowledgeRetrievalProvider.requests()).isEmpty();
    }

    @Test
    void simpleFactWithClientRequestIdPersistsCompletedReplayRecordWithoutExposingPollingJob() {
        ChatRequest original = new ChatRequest("u1", "s-direct", "1+1等于几", "data-structure", false, false, "client-direct-1");

        ChatResponse first = service.chatSync(original, "req-direct-original", SourcePolicy.OPEN_TOOLS);
        ChatResponse duplicate = service.chatSync(
                new ChatRequest("u1", "s-changed", "详细解释 TCP 三次握手", "computer-network", false, false, "client-direct-1"),
                "req-direct-duplicate",
                SourcePolicy.OPEN_TOOLS
        );

        assertThat(first.status()).isEqualTo(Contracts.ChatResponseStatuses.COMPLETED);
        assertThat(first.finalAnswer()).isEqualTo("2");
        assertThat(first.jobId()).isNull();
        assertThat(duplicate.status()).isEqualTo(Contracts.ChatResponseStatuses.COMPLETED);
        assertThat(duplicate.jobId()).isNull();
        assertThat(duplicate.requestId()).isEqualTo("req-direct-original");
        assertThat(duplicate.sessionId()).isEqualTo("s-direct");
        assertThat(duplicate.finalAnswer()).isEqualTo("2");
        assertThat(publisher.commands()).isEmpty();
        assertThat(knowledgeRetrievalProvider.requests()).isEmpty();

        assertThat(repository.findRecentByUserId("u1", 10)).singleElement().satisfies(job -> {
            assertThat(job.status()).isEqualTo(ChatJobStatus.COMPLETED);
            assertThat(job.result().finalAnswer()).isEqualTo("2");
            assertThat(job.result().jobId()).isNull();
        });
    }

    @Test
    void notebookOnlyFreshDirectReplayDoesNotExposePollingJob() {
        ChatRequest original = new ChatRequest(
                "u1",
                "s-fresh",
                "今天 HTTP 最新版本是什么？",
                "data-structure",
                true,
                false,
                "client-direct-fresh"
        );

        ChatResponse first = service.chatSync(original, "req-fresh-original", SourcePolicy.NOTEBOOK_ONLY);
        ChatResponse duplicate = service.chatSync(
                new ChatRequest("u1", "s-changed", "详细解释 TCP 三次握手", "computer-network", false, false, "client-direct-fresh"),
                "req-fresh-duplicate",
                SourcePolicy.OPEN_TOOLS
        );

        assertThat(first.status()).isEqualTo(Contracts.ChatResponseStatuses.COMPLETED);
        assertThat(first.questionType()).isEqualTo(Contracts.ChatResponseQuestionTypes.REALTIME_OR_FRESH);
        assertThat(first.route()).isEqualTo(Contracts.ChatResponseRoutes.LIMITED);
        assertThat(first.jobId()).isNull();
        assertThat(first.webSearchAttempted()).isFalse();
        assertThat(duplicate.jobId()).isNull();
        assertThat(duplicate.requestId()).isEqualTo("req-fresh-original");
        assertThat(duplicate.sessionId()).isEqualTo("s-fresh");
        assertThat(duplicate.questionType()).isEqualTo(Contracts.ChatResponseQuestionTypes.REALTIME_OR_FRESH);
        assertThat(duplicate.route()).isEqualTo(Contracts.ChatResponseRoutes.LIMITED);
        assertThat(publisher.commands()).isEmpty();
        assertThat(knowledgeRetrievalProvider.requests()).isEmpty();
    }

    @Test
    void tutoringRequestReturnsPendingJobAndPublishesQaTask() {
        ChatRequest request = new ChatRequest("u1", "s1", "详细解释 TCP 三次握手", "computer-network", false, false, null);

        ChatResponse response = service.chatSync(request, "req-pending", SourcePolicy.OPEN_TOOLS);

        assertThat(response.status()).isEqualTo(Contracts.ChatResponseStatuses.PENDING);
        assertThat(response.jobId()).isEqualTo("req-pending");
        assertThat(response.retryAfterMs()).isEqualTo(75);
        assertThat(response.retryable()).isTrue();
        assertThat(publisher.commands()).hasSize(1);
        assertThat(publisher.commands().getFirst().taskType()).isEqualTo(AiTaskType.QA);
        assertThat(publisher.commands().getFirst().allowWeb()).isFalse();
        assertThat(publisher.commands().getFirst().chatModel()).isEqualTo("deepseek-v4-pro");
        assertThat(publisher.commands().getFirst().deadlineMs()).isEqualTo(60_000);
        assertThat(publisher.commands().getFirst().payload()).containsEntry("chat_model", "deepseek-v4-pro");
        assertThat(publisher.commands().getFirst().payload()).containsEntry("internal_evidence_count", 1);
        List<Map<String, Object>> internalEvidence = (List<Map<String, Object>>) publisher.commands().getFirst().payload().get("internal_evidence");
        assertThat(internalEvidence.getFirst())
                .containsEntry("id", "chunk-1")
                .containsEntry("source_type", "notebook");
        assertThat(knowledgeRetrievalProvider.requests()).containsExactly("u1|computer-network|详细解释 TCP 三次握手|5");
    }

    @Test
    void practiceGenerationReturnsPendingPracticeRouteAndPublishesPracticeTask() {
        ChatRequest request = new ChatRequest("u1", "s1", "给我出一道栈的练习题", "data-structure", false, false, null);

        ChatResponse response = service.chatSync(request, "req-practice-pending", SourcePolicy.OPEN_TOOLS);

        assertThat(response.status()).isEqualTo(Contracts.ChatResponseStatuses.PENDING);
        assertThat(response.questionType()).isEqualTo("practice_generation");
        assertThat(response.route()).isEqualTo("practice");
        assertThat(response.webSearchAttempted()).isFalse();
        assertThat(publisher.commands()).hasSize(1);
        AiTaskCommand published = publisher.commands().getFirst();
        assertThat(published.taskType()).isEqualTo(AiTaskType.PRACTICE_GENERATION);
        assertThat(published.allowWeb()).isFalse();
        assertThat(published.payload()).containsEntry("question_type", "practice_generation");
        assertThat(published.payload()).containsEntry("route", "PRACTICE_GENERATION");
        assertThat(published.payload()).containsEntry("internal_evidence_count", 0);
        assertThat(knowledgeRetrievalProvider.requests()).isEmpty();
    }

    @Test
    void practiceGenerationIntentWithSimpleArithmeticDoesNotDirectAnswer() {
        ChatRequest request = new ChatRequest("u1", "s1", "给我出一道 1+1 的练习题", "data-structure", false, false, null);

        ChatResponse response = service.chatSync(request, "req-practice-math", SourcePolicy.OPEN_TOOLS);

        assertThat(response.status()).isEqualTo(Contracts.ChatResponseStatuses.PENDING);
        assertThat(response.questionType()).isEqualTo(Contracts.ChatResponseQuestionTypes.PRACTICE_GENERATION);
        assertThat(response.route()).isEqualTo(Contracts.ChatResponseRoutes.PRACTICE);
        assertThat(response.finalAnswer()).isNotEqualTo("2");
        assertThat(publisher.commands()).hasSize(1);
        assertThat(publisher.commands().getFirst().taskType()).isEqualTo(AiTaskType.PRACTICE_GENERATION);
        assertThat(knowledgeRetrievalProvider.requests()).isEmpty();
    }

    @Test
    void tutoringRequestReturnsCompletedInlineWhenWorkerFinishesWithinBudget() {
        ChatRequest request = new ChatRequest("u1", "s1", "详细解释 TCP 三次握手", "computer-network", false, false, null);
        List<AiTaskCommand> published = new ArrayList<>();
        service = newService(command -> {
            published.add(command);
            repository.markCompleted(
                    command.taskId(),
                    completedWorkerResponse(request, command.requestId(), command.taskId(), "TCP 三次握手用于建立可靠连接。")
            );
        }, 1);

        ChatResponse response = service.chatSync(request, "req-inline-complete", SourcePolicy.OPEN_TOOLS);

        assertThat(response.status()).isEqualTo(Contracts.ChatResponseStatuses.COMPLETED);
        assertThat(response.jobId()).isEqualTo("req-inline-complete");
        assertThat(response.retryAfterMs()).isNull();
        assertThat(response.retryable()).isFalse();
        assertThat(response.finalAnswer()).contains("TCP 三次握手");
        assertThat(published).hasSize(1);
    }

    @Test
    void tutoringRequestReturnsFailedInlineWhenWorkerFailsWithinBudget() {
        ChatRequest request = new ChatRequest("u1", "s1", "详细解释 TCP 三次握手", "computer-network", false, false, null);
        service = newService(command -> repository.markFailed(
                command.taskId(),
                Map.of(
                        "code", "workflow_error",
                        "error", "Python AI Worker 未能完成本轮任务。",
                        "retryable", true
                )
        ), 1);

        ChatResponse response = service.chatSync(request, "req-inline-failed", SourcePolicy.OPEN_TOOLS);

        assertThat(response.status()).isEqualTo(Contracts.ChatResponseStatuses.FAILED);
        assertThat(response.jobId()).isEqualTo("req-inline-failed");
        assertThat(response.finalAnswer()).contains("Python AI Worker 未能完成本轮任务");
        assertThat(response.streamingDegradedReason()).isEqualTo("workflow_error");
        assertThat(response.retryable()).isTrue();
        assertThat(response.retryAfterMs()).isEqualTo(75);
    }

    @Test
    void aiTaskPublishFailureMarksDurableJobFailedAndDuplicateDoesNotRepublish() {
        ChatRequest request = new ChatRequest("u1", "s1", "详细解释 TCP 三次握手", "computer-network", false, false, "client-publish-failed");
        List<AiTaskCommand> attempts = new ArrayList<>();
        service = newService(command -> {
            attempts.add(command);
            throw new IllegalStateException("rabbitmq unavailable");
        }, 0);

        ChatResponse first = service.chatSync(request, "req-publish-failed", SourcePolicy.OPEN_TOOLS);
        ChatResponse duplicate = service.chatSync(request, "req-publish-failed-duplicate", SourcePolicy.OPEN_TOOLS);

        assertThat(first.status()).isEqualTo(Contracts.ChatResponseStatuses.FAILED);
        assertThat(first.jobId()).startsWith("chat-sync-");
        assertThat(first.requestId()).isEqualTo("req-publish-failed");
        assertThat(first.finalAnswer()).contains("无法把任务发送给 AI Worker");
        assertThat(first.streamingDegradedReason()).isEqualTo("rabbitmq_publish_failed");
        assertThat(first.retryable()).isTrue();
        assertThat(first.retryAfterMs()).isEqualTo(75);
        assertThat(duplicate.status()).isEqualTo(Contracts.ChatResponseStatuses.FAILED);
        assertThat(duplicate.jobId()).isEqualTo(first.jobId());
        assertThat(duplicate.requestId()).isEqualTo("req-publish-failed");
        assertThat(duplicate.retryAfterMs()).isEqualTo(75);
        assertThat(attempts).hasSize(1);
        assertThat(knowledgeRetrievalProvider.requests()).hasSize(1);
        ChatAsyncJob job = repository.findByJobId(first.jobId()).orElseThrow();
        assertThat(job.status()).isEqualTo(ChatJobStatus.FAILED);
        assertThat(job.error())
                .containsEntry("code", "ai_task_publish_failed")
                .containsEntry("reason", "rabbitmq_publish_failed")
                .containsEntry("retryable", true)
                .containsEntry("request_id", "req-publish-failed")
                .containsEntry("task_id", first.jobId());
        assertThat(service.getJob("u1", first.jobId()).error()).containsEntry("code", "ai_task_publish_failed");
    }

    @Test
    void practiceGenerationFailureKeepsPracticeClassificationAndDoesNotRepublish() {
        ChatRequest request = new ChatRequest("u1", "s1", "给我出一道栈的练习题", "data-structure", false, false, "client-practice-publish-failed");
        List<AiTaskCommand> attempts = new ArrayList<>();
        service = newService(command -> {
            attempts.add(command);
            throw new IllegalStateException("rabbitmq unavailable");
        }, 0);

        ChatResponse first = service.chatSync(request, "req-practice-publish-failed", SourcePolicy.OPEN_TOOLS);
        ChatResponse duplicate = service.chatSync(request, "req-practice-publish-failed-duplicate", SourcePolicy.OPEN_TOOLS);

        assertThat(first.status()).isEqualTo(Contracts.ChatResponseStatuses.FAILED);
        assertThat(first.questionType()).isEqualTo("practice_generation");
        assertThat(first.route()).isEqualTo("practice");
        assertThat(first.sourceUsage()).isEqualTo(SourcePolicy.OPEN_TOOLS.wireValue());
        assertThat(first.streamingDegradedReason()).isEqualTo("rabbitmq_publish_failed");
        assertThat(first.retryable()).isTrue();
        assertThat(first.retryAfterMs()).isEqualTo(75);
        assertThat(duplicate.status()).isEqualTo(Contracts.ChatResponseStatuses.FAILED);
        assertThat(duplicate.jobId()).isEqualTo(first.jobId());
        assertThat(duplicate.requestId()).isEqualTo("req-practice-publish-failed");
        assertThat(duplicate.retryAfterMs()).isEqualTo(75);
        assertThat(duplicate.questionType()).isEqualTo("practice_generation");
        assertThat(duplicate.route()).isEqualTo("practice");
        assertThat(attempts).hasSize(1);
        assertThat(attempts.getFirst().taskType()).isEqualTo(AiTaskType.PRACTICE_GENERATION);
        assertThat(knowledgeRetrievalProvider.requests()).isEmpty();
    }

    @Test
    void freshQuestionWithAllowWebPublishesQaTaskWithWebEnabled() {
        ChatRequest request = new ChatRequest("u1", "s1", "今年 GPT 发布到哪个版本了", "data-structure", false, true, null);

        ChatResponse response = service.chatSync(request, "req-web", SourcePolicy.OPEN_TOOLS);

        assertThat(response.status()).isEqualTo(Contracts.ChatResponseStatuses.PENDING);
        assertThat(publisher.commands()).hasSize(1);
        assertThat(publisher.commands().getFirst().taskType()).isEqualTo(AiTaskType.QA);
        assertThat(publisher.commands().getFirst().allowWeb()).isTrue();
    }

    @Test
    void freshQuestionWithoutAllowWebCompletesLimitedWithoutPublishing() {
        ChatRequest request = new ChatRequest("u1", "s1", "今年 GPT 发布到哪个版本了", "data-structure", false, false, null);

        ChatResponse response = service.chatSync(request, "req-no-web", SourcePolicy.OPEN_TOOLS);

        assertThat(response.status()).isEqualTo(Contracts.ChatResponseStatuses.COMPLETED);
        assertThat(response.route()).isEqualTo("limited");
        assertThat(response.webSearchAttempted()).isFalse();
        assertThat(publisher.commands()).isEmpty();
    }

    @Test
    void metaToolUsageReadsLatestCompletedTraceOnly() {
        ChatRequest originalRequest = new ChatRequest("u1", "s1", "详细解释 TCP 三次握手", "computer-network", false, true, null);
        ChatResponse pending = service.chatSync(originalRequest, "req-traced", SourcePolicy.OPEN_TOOLS);
        ChatResponse completed = ChatResponse.completedDirect(
                originalRequest,
                "req-traced",
                "concept",
                "explain",
                "TCP 三次握手用于建立可靠连接。",
                Map.of("topic", "TCP", "thinking", "done", "steps", List.of("SYN", "SYN-ACK", "ACK")),
                Map.of(
                        "hasWebSearchTool", true,
                        "webSearchEnabled", true,
                        "toolCallCount", 2,
                        "toolCalls", List.of(Map.of("name", "web_search")),
                        "didUseWebSearch", true,
                        "didUseAnyTool", true
                )
        );
        repository.markCompleted(pending.jobId(), completed);
        ChatRequest metaRequest = new ChatRequest("u1", "s1", "上一轮有没有联网搜索", "computer-network", false, false, null);

        ChatResponse response = service.chatSync(metaRequest, "req-meta", SourcePolicy.OPEN_TOOLS);

        assertThat(response.status()).isEqualTo(Contracts.ChatResponseStatuses.COMPLETED);
        assertThat(response.questionType()).isEqualTo("meta_tool_usage");
        assertThat(response.finalAnswer()).contains("包含联网搜索");
        assertThat(response.toolInvocationTrace()).containsEntry("toolCallCount", 2);
        assertThat(publisher.commands()).hasSize(1);
    }

    @Test
    void metaToolUsageReadsStringBooleanTraceFlags() {
        ChatRequest originalRequest = new ChatRequest("u1", "s1", "详细解释 TCP 三次握手", "computer-network", false, true, null);
        ChatResponse pending = service.chatSync(originalRequest, "req-traced-string-bool", SourcePolicy.OPEN_TOOLS);
        repository.markCompleted(pending.jobId(), ChatResponse.completedDirect(
                originalRequest,
                "req-traced-string-bool",
                "concept",
                "explain",
                "TCP 三次握手用于建立可靠连接。",
                Map.of("topic", "TCP"),
                Map.of(
                        "toolCallCount", "2",
                        "didUseAnyTool", "true",
                        "didUseWebSearch", "true"
                )
        ));
        ChatRequest metaRequest = new ChatRequest("u1", "s1", "上一轮有没有联网搜索", "computer-network", false, false, null);

        ChatResponse response = service.chatSync(metaRequest, "req-meta-string-bool", SourcePolicy.OPEN_TOOLS);

        assertThat(response.status()).isEqualTo(Contracts.ChatResponseStatuses.COMPLETED);
        assertThat(response.questionType()).isEqualTo("meta_tool_usage");
        assertThat(response.finalAnswer()).contains("包含联网搜索");
        assertThat(response.toolInvocationTrace()).containsEntry("didUseWebSearch", "true");
    }

    @Test
    void metaToolUsageIntentWithSimpleArithmeticDoesNotDirectAnswer() {
        ChatRequest originalRequest = new ChatRequest("u1", "s1", "详细解释 TCP 三次握手", "computer-network", false, true, null);
        ChatResponse pending = service.chatSync(originalRequest, "req-traced-math-meta", SourcePolicy.OPEN_TOOLS);
        repository.markCompleted(pending.jobId(), ChatResponse.completedDirect(
                originalRequest,
                "req-traced-math-meta",
                "concept",
                "explain",
                "TCP 三次握手用于建立可靠连接。",
                Map.of("topic", "TCP"),
                Map.of(
                        "toolCallCount", 1,
                        "toolCalls", List.of(Map.of("name", "web_search")),
                        "didUseAnyTool", true,
                        "didUseWebSearch", true
                )
        ));
        ChatRequest metaRequest = new ChatRequest("u1", "s1", "上一轮回答 1+1 时有没有联网搜索", "computer-network", false, false, null);

        ChatResponse response = service.chatSync(metaRequest, "req-meta-math", SourcePolicy.OPEN_TOOLS);

        assertThat(response.status()).isEqualTo(Contracts.ChatResponseStatuses.COMPLETED);
        assertThat(response.questionType()).isEqualTo(Contracts.ChatResponseQuestionTypes.META_TOOL_USAGE);
        assertThat(response.route()).isEqualTo(Contracts.ChatResponseRoutes.META);
        assertThat(response.finalAnswer()).contains("包含联网搜索");
        assertThat(response.finalAnswer()).isNotEqualTo("2");
        assertThat(publisher.commands()).hasSize(1);
    }

    @Test
    void normalQaRequestDoesNotInjectPreviousToolTraceIntoAiPayload() {
        ChatRequest tracedRequest = new ChatRequest("u1", "s1", "详细解释 TCP 三次握手", "computer-network", false, true, null);
        ChatResponse tracedPending = service.chatSync(tracedRequest, "req-traced-normal-boundary", SourcePolicy.OPEN_TOOLS);
        repository.markCompleted(tracedPending.jobId(), ChatResponse.completedDirect(
                tracedRequest,
                "req-traced-normal-boundary",
                "concept",
                "explain",
                "TCP 三次握手用于建立可靠连接。",
                Map.of("topic", "TCP"),
                Map.of(
                        "toolCallCount", 3,
                        "toolCalls", List.of(Map.of("name", "web_search")),
                        "didUseAnyTool", true,
                        "didUseWebSearch", true
                )
        ));
        ChatRequest normalRequest = new ChatRequest("u1", "s1", "继续解释 TCP 拥塞控制", "computer-network", false, false, null);

        ChatResponse response = service.chatSync(normalRequest, "req-normal-after-trace", SourcePolicy.OPEN_TOOLS);

        assertThat(response.status()).isEqualTo(Contracts.ChatResponseStatuses.PENDING);
        assertThat(publisher.commands()).hasSize(2);
        AiTaskCommand normalCommand = publisher.commands().get(1);
        assertThat(normalCommand.taskType()).isEqualTo(AiTaskType.QA);
        assertThat(normalCommand.payload()).containsEntry("question", "继续解释 TCP 拥塞控制");
        assertThat(normalCommand.payload()).doesNotContainKeys(
                "tool_invocation_trace",
                "toolInvocationTrace",
                "previous_tool_trace",
                "trace_records",
                "tool_calls",
                "external_tool_calls"
        );
        assertThat(normalCommand.payload().toString())
                .doesNotContain("didUseWebSearch")
                .doesNotContain("toolCallCount")
                .doesNotContain("web_search");
    }

    @Test
    void internalTraceReadModelReturnsLatestTraceEnvelope() {
        ChatRequest request = new ChatRequest("u1", "s1", "详细解释 TCP 三次握手", "computer-network", false, true, null);
        ChatResponse pending = service.chatSync(request, "req-internal-trace", SourcePolicy.OPEN_TOOLS);
        ChatResponse completed = ChatResponse.completedDirect(
                request,
                "req-internal-trace",
                "concept",
                "explain",
                "TCP 三次握手用于建立可靠连接。",
                Map.of("topic", "TCP", "thinking", "done", "steps", List.of("SYN", "SYN-ACK", "ACK")),
                Map.of("toolCallCount", 1, "didUseAnyTool", true, "didUseWebSearch", false)
        );
        repository.markCompleted(pending.jobId(), completed);

        Map<String, Object> trace = service.getLatestTrace("u1", "s1");

        assertThat(trace).containsEntry("user_id", "u1");
        assertThat(trace).containsEntry("session_id", "s1");
        assertThat(trace).containsEntry("has_trace", true);
        assertThat((Map<String, Object>) trace.get("tool_invocation_trace")).containsEntry("toolCallCount", 1);
    }

    @Test
    void internalTraceReadModelIsScopedByUserAndSession() {
        ChatRequest userOneRequest = new ChatRequest("u1", "shared-session", "详细解释 TCP 三次握手", "computer-network", false, true, null);
        ChatResponse userOnePending = service.chatSync(userOneRequest, "req-trace-u1", SourcePolicy.OPEN_TOOLS);
        repository.markCompleted(userOnePending.jobId(), ChatResponse.completedDirect(
                userOneRequest,
                "req-trace-u1",
                "concept",
                "explain",
                "u1 trace",
                Map.of("topic", "TCP"),
                Map.of("toolCallCount", 1, "didUseAnyTool", true, "didUseWebSearch", false)
        ));
        ChatRequest userTwoRequest = new ChatRequest("u2", "shared-session", "详细解释 TCP 三次握手", "computer-network", false, true, null);
        ChatResponse userTwoPending = service.chatSync(userTwoRequest, "req-trace-u2", SourcePolicy.OPEN_TOOLS);
        repository.markCompleted(userTwoPending.jobId(), ChatResponse.completedDirect(
                userTwoRequest,
                "req-trace-u2",
                "concept",
                "explain",
                "u2 trace",
                Map.of("topic", "TCP"),
                Map.of("toolCallCount", 9, "didUseAnyTool", true, "didUseWebSearch", true)
        ));

        Map<String, Object> trace = service.getLatestTrace("u1", "shared-session");

        assertThat(trace).containsEntry("user_id", "u1");
        assertThat(trace).containsEntry("session_id", "shared-session");
        assertThat(trace).containsEntry("has_trace", true);
        assertThat((Map<String, Object>) trace.get("tool_invocation_trace"))
                .containsEntry("toolCallCount", 1)
                .containsEntry("didUseWebSearch", false);

        Map<String, Object> crossUserTrace = service.getLatestTrace("u3", "shared-session");
        assertThat(crossUserTrace).containsEntry("user_id", "u3");
        assertThat(crossUserTrace).containsEntry("session_id", "shared-session");
        assertThat(crossUserTrace).containsEntry("has_trace", false);
        assertThat((Map<String, Object>) crossUserTrace.get("tool_invocation_trace")).isEmpty();
    }

    @Test
    void duplicateClientRequestIdReturnsSameJobAndDoesNotRepublish() {
        ChatRequest request = new ChatRequest("u1", "s1", "详细解释 TCP 三次握手", "computer-network", false, false, "client-1");

        ChatResponse first = service.chatSync(request, "req-original", SourcePolicy.OPEN_TOOLS);
        ChatResponse duplicate = service.chatSync(request, "req-duplicate", SourcePolicy.OPEN_TOOLS);

        assertThat(first.status()).isEqualTo(Contracts.ChatResponseStatuses.PENDING);
        assertThat(duplicate.status()).isEqualTo(Contracts.ChatResponseStatuses.PENDING);
        assertThat(duplicate.jobId()).isEqualTo(first.jobId());
        assertThat(duplicate.requestId()).isEqualTo("req-original");
        assertThat(publisher.commands()).hasSize(1);
        assertThat(knowledgeRetrievalProvider.requests()).hasSize(1);
    }

    @Test
    void duplicateClientRequestIdUsesDurableRouteColumnWhenPayloadRouteIsMissing() {
        String clientRequestId = "client-route-column-replay";
        String jobId = new ChatJobIdFactory().create("u1", "req-unused", clientRequestId);
        repository.createIfAbsent(new ChatAsyncJob(
                jobId,
                "u1",
                "s-practice-original",
                "s-practice-original",
                clientRequestId,
                "req-practice-original",
                "req-practice-original",
                ChatJobStatus.PENDING,
                Map.of(
                        "question", "给我出一道栈的练习题",
                        "subject_id", "data-structure",
                        "source_policy", SourcePolicy.OPEN_TOOLS.wireValue(),
                        "question_type", Contracts.ChatResponseQuestionTypes.PRACTICE_GENERATION
                ),
                "",
                "",
                "",
                "PRACTICE_GENERATION",
                null,
                null,
                Instant.now().plusSeconds(60),
                Instant.now(),
                Instant.now()
        ));

        ChatResponse duplicate = service.chatSync(
                new ChatRequest("u1", "s-changed", "1+1等于几", "computer-network", false, false, clientRequestId),
                "req-duplicate",
                SourcePolicy.NOTEBOOK_ONLY
        );

        assertThat(duplicate.status()).isEqualTo(Contracts.ChatResponseStatuses.PENDING);
        assertThat(duplicate.jobId()).isEqualTo(jobId);
        assertThat(duplicate.requestId()).isEqualTo("req-practice-original");
        assertThat(duplicate.sessionId()).isEqualTo("s-practice-original");
        assertThat(duplicate.questionType()).isEqualTo(Contracts.ChatResponseQuestionTypes.PRACTICE_GENERATION);
        assertThat(duplicate.route()).isEqualTo(Contracts.ChatResponseRoutes.PRACTICE);
        assertThat(duplicate.finalAnswer()).isNotEqualTo("2");
        assertThat(publisher.commands()).isEmpty();
        assertThat(knowledgeRetrievalProvider.requests()).isEmpty();
    }

    @Test
    void duplicateClientRequestIdReusesDurableJobBeforeDirectDecision() {
        ChatRequest original = new ChatRequest("u1", "s-original", "详细解释 TCP 三次握手", "computer-network", false, false, "client-retry-direct");

        ChatResponse first = service.chatSync(original, "req-original", SourcePolicy.OPEN_TOOLS);
        ChatRequest changedRetry = new ChatRequest("u1", "s-changed", "1+1等于几", "data-structure", false, false, "client-retry-direct");
        ChatResponse duplicate = service.chatSync(changedRetry, "req-duplicate", SourcePolicy.OPEN_TOOLS);

        assertThat(first.status()).isEqualTo(Contracts.ChatResponseStatuses.PENDING);
        assertThat(duplicate.status()).isEqualTo(Contracts.ChatResponseStatuses.PENDING);
        assertThat(duplicate.jobId()).isEqualTo(first.jobId());
        assertThat(duplicate.requestId()).isEqualTo("req-original");
        assertThat(duplicate.sessionId()).isEqualTo("s-original");
        assertThat(duplicate.questionType()).isEqualTo("concept");
        assertThat(duplicate.route()).isEqualTo("explain");
        assertThat(duplicate.finalAnswer()).isNotEqualTo("2");
        assertThat(publisher.commands()).hasSize(1);
        assertThat(knowledgeRetrievalProvider.requests())
                .containsExactly("u1|computer-network|详细解释 TCP 三次握手|5");
    }

    @Test
    void duplicateClientRequestIdExpiresStalePendingJobWithoutRepublish() {
        ChatRequest request = new ChatRequest("u1", "s1", "详细解释 TCP 三次握手", "computer-network", false, false, "client-expired");

        ChatResponse first = service.chatSync(request, "req-original", SourcePolicy.OPEN_TOOLS);
        repository.forceExpiresAt(first.jobId(), Instant.EPOCH);
        ChatResponse duplicate = service.chatSync(request, "req-duplicate", SourcePolicy.OPEN_TOOLS);

        assertThat(duplicate.status()).isEqualTo(Contracts.ChatResponseStatuses.FAILED);
        assertThat(duplicate.jobId()).isEqualTo(first.jobId());
        assertThat(duplicate.requestId()).isEqualTo("req-original");
        assertThat(duplicate.finalAnswer()).contains("已过期");
        assertThat(publisher.commands()).hasSize(1);
        assertThat(knowledgeRetrievalProvider.requests()).hasSize(1);
        assertThat(repository.findByJobId(first.jobId()))
                .get()
                .extracting(ChatAsyncJob::status)
                .isEqualTo(ChatJobStatus.FAILED);
    }

    @Test
    void reusedRequestIdCannotReplayAnotherUsersJob() {
        ChatRequest original = new ChatRequest("u1", "s1", "详细解释 TCP 三次握手", "computer-network", false, false, null);
        ChatRequest otherUser = new ChatRequest("u2", "s1", "详细解释 TCP 三次握手", "computer-network", false, false, null);

        service.chatSync(original, "req-shared", SourcePolicy.OPEN_TOOLS);

        assertThatThrownBy(() -> service.chatSync(otherUser, "req-shared", SourcePolicy.OPEN_TOOLS))
                .isInstanceOf(ChatJobNotFoundException.class);
        assertThat(publisher.commands()).hasSize(1);
        assertThat(knowledgeRetrievalProvider.requests()).hasSize(1);
    }

    @Test
    void pollingCompletedJobReturnsStoredResponse() {
        ChatRequest request = new ChatRequest("u1", "s1", "详细解释 TCP 三次握手", "computer-network", false, false, null);
        ChatResponse pending = service.chatSync(request, "req-complete", SourcePolicy.OPEN_TOOLS);
        ChatResponse completed = ChatResponse.completedDirect(
                request,
                "req-complete",
                "concept",
                "explain",
                "TCP 三次握手用于建立可靠连接。",
                Map.of("topic", "TCP", "thinking", "done", "steps", List.of("SYN", "SYN-ACK", "ACK")),
                Map.of()
        );

        repository.markCompleted(pending.jobId(), completed);
        var polled = service.getJob("u1", pending.jobId());

        assertThat(polled.status()).isEqualTo(Contracts.ChatJobResponseStatuses.COMPLETED);
        assertThat(polled.retryable()).isFalse();
        assertThat(polled.response().finalAnswer()).isEqualTo("TCP 三次握手用于建立可靠连接。");
    }

    @Test
    void pollingFailedJobReturnsStoredError() {
        ChatRequest request = new ChatRequest("u1", "s1", "详细解释 TCP 三次握手", "computer-network", false, false, null);
        ChatResponse pending = service.chatSync(request, "req-failed", SourcePolicy.OPEN_TOOLS);

        repository.markFailed(pending.jobId(), Map.of(
                "code", "workflow_error",
                "error", "Python AI Worker 未能完成本轮任务。",
                "retryable", true
        ));
        var polled = service.getJob("u1", pending.jobId());

        assertThat(polled.status()).isEqualTo(Contracts.ChatJobResponseStatuses.FAILED);
        assertThat(polled.retryable()).isTrue();
        assertThat(polled.error())
                .containsEntry("code", "workflow_error")
                .containsEntry("reason", "workflow_error")
                .containsEntry("request_id", "req-failed")
                .containsEntry("task_id", pending.jobId())
                .containsEntry("job_id", pending.jobId())
                .containsEntry("retryable", true);
    }

    @Test
    void pollingFailedJobNormalizesSparseStoredError() {
        ChatRequest request = new ChatRequest("u1", "s1", "详细解释 TCP 三次握手", "computer-network", false, false, null);
        ChatResponse pending = service.chatSync(request, "req-failed-sparse", SourcePolicy.OPEN_TOOLS);

        repository.markFailed(pending.jobId(), Map.of("message", "worker stopped before returning details"));
        var polled = service.getJob("u1", pending.jobId());

        assertThat(polled.status()).isEqualTo(Contracts.ChatJobResponseStatuses.FAILED);
        assertThat(polled.retryable()).isFalse();
        assertThat(polled.error())
                .containsEntry("code", "chat_job_failed")
                .containsEntry("reason", "chat_job_failed")
                .containsEntry("error", "worker stopped before returning details")
                .containsEntry("request_id", "req-failed-sparse")
                .containsEntry("task_id", pending.jobId())
                .containsEntry("job_id", pending.jobId())
                .containsEntry("retryable", false);
    }

    @Test
    void pollingFailedJobNormalizesStringRetryableFlag() {
        ChatRequest request = new ChatRequest("u1", "s1", "详细解释 TCP 三次握手", "computer-network", false, false, null);
        ChatResponse pending = service.chatSync(request, "req-failed-string-retryable", SourcePolicy.OPEN_TOOLS);

        repository.markFailed(pending.jobId(), Map.of(
                "code", "workflow_error",
                "error", "Python AI Worker 未能完成本轮任务。",
                "retryable", "true"
        ));
        var polled = service.getJob("u1", pending.jobId());

        assertThat(polled.status()).isEqualTo(Contracts.ChatJobResponseStatuses.FAILED);
        assertThat(polled.retryable()).isTrue();
        assertThat(polled.error()).containsEntry("retryable", true);
    }

    @Test
    void expiredPendingJobIsPersistedAsFailedDuringPolling() {
        ChatRequest request = new ChatRequest("u1", "s1", "详细解释 TCP 三次握手", "computer-network", false, false, null);
        ChatAsyncJob expired = ChatAsyncJob.pending("job-expired", request, "req-expired", Map.of("route", "QA_GRAPH"), Instant.EPOCH);
        repository.createIfAbsent(expired);

        var polled = service.getJob("u1", "job-expired");

        assertThat(polled.status()).isEqualTo(Contracts.ChatJobResponseStatuses.FAILED);
        assertThat(polled.retryable()).isFalse();
        assertThat(polled.retryAfterMs()).isEqualTo(75);
        assertThat(polled.error())
                .containsEntry("code", "chat_job_expired")
                .containsEntry("task_id", "job-expired")
                .containsEntry("job_id", "job-expired")
                .containsEntry("request_id", "req-expired");
        assertThat(repository.findByJobId("job-expired"))
                .get()
                .extracting(ChatAsyncJob::status)
                .isEqualTo(ChatJobStatus.FAILED);
    }

    @Test
    void sessionListBuildsCompatibilityReadModelFromDurableJobs() {
        ChatRequest request = new ChatRequest("u1", "s-readable", "详细解释 TCP 三次握手", "computer-network", false, false, null);
        ChatResponse pending = service.chatSync(request, "req-readable", SourcePolicy.OPEN_TOOLS);
        ChatResponse completed = ChatResponse.completedDirect(
                request,
                "req-readable",
                "concept",
                "explain",
                "TCP 三次握手用于建立可靠连接。",
                Map.of("topic", "TCP", "thinking", "done", "steps", List.of("SYN", "SYN-ACK", "ACK")),
                Map.of()
        );
        repository.markCompleted(pending.jobId(), completed);

        List<ChatSessionView> sessions = service.listSessions("u1");

        assertThat(sessions).hasSize(1);
        assertThat(sessions.getFirst().id()).isEqualTo("s-readable");
        assertThat(sessions.getFirst().subjectId()).isEqualTo("computer-network");
        assertThat(sessions.getFirst().title()).contains("TCP");
        assertThat(sessions.getFirst().messages()).hasSize(2);
        assertThat(sessions.getFirst().messages().get(1)).containsEntry("role", "assistant");
    }

    @Test
    void deletingSessionRemovesOnlyThatUsersJobsForTheSession() {
        service.chatSync(new ChatRequest("u1", "s-delete", "详细解释 TCP 三次握手", "computer-network", false, false, null), "req-delete", SourcePolicy.OPEN_TOOLS);
        service.chatSync(new ChatRequest("u2", "s-delete", "详细解释 TCP 三次握手", "computer-network", false, false, null), "req-other-user", SourcePolicy.OPEN_TOOLS);

        ChatApplicationService.DeleteSessionResult result = service.deleteSession("u1", "s-delete");

        assertThat(result.message()).isEqualTo("已删除会话");
        assertThat(result.deletedCount()).isEqualTo(1L);
        assertThat(service.listSessions("u1")).isEmpty();
        assertThat(service.listSessions("u2")).hasSize(1);
    }

    @Test
    void internalMasteryEvaluationPublishesMasteryTaskAndIsIdempotent() {
        MasteryEvaluationCommand command = new MasteryEvaluationCommand(
                "u1",
                "mastery-session",
                "computer-network",
                "评估 HTTP 掌握度",
                "mastery-client-1",
                Map.of("learning_events", List.of(Map.of("id", "event-1", "event_type", "practice_attempted")))
        );

        var first = service.startMasteryEvaluation(command, "req-mastery");
        var duplicate = service.startMasteryEvaluation(command, "req-mastery-duplicate");

        assertThat(first.status()).isEqualTo(Contracts.InternalAiJobResponseStatuses.PENDING);
        assertThat(first.jobId()).startsWith("mastery-evaluation-");
        assertThat(duplicate.jobId()).isEqualTo(first.jobId());
        assertThat(duplicate.requestId()).isEqualTo("req-mastery");
        assertThat(publisher.commands()).hasSize(1);
        AiTaskCommand published = publisher.commands().getFirst();
        assertThat(published.taskType()).isEqualTo(AiTaskType.MASTERY_EVALUATION);
        assertThat(published.sourcePolicy()).isEqualTo(SourcePolicy.NOTEBOOK_ONLY);
        assertThat(published.allowWeb()).isFalse();
        assertThat(published.deadlineMs()).isEqualTo(60_000);
        assertThat(published.clientRequestId()).isEqualTo("mastery-evaluation:mastery-client-1");
        assertThat(published.payload()).containsEntry("client_request_id", "mastery-client-1");
        assertThat(published.payload()).containsEntry("task_type", "mastery_evaluation");
        assertThat(published.payload()).containsKey("learning_events");
        assertThat(knowledgeRetrievalProvider.requests()).isEmpty();
    }

    @Test
    void duplicateMasteryEvaluationExpiresStalePendingJobWithoutRepublish() {
        MasteryEvaluationCommand command = new MasteryEvaluationCommand(
                "u1",
                "mastery-session",
                "computer-network",
                "评估 HTTP 掌握度",
                "mastery-client-expired",
                Map.of("learning_events", List.of(Map.of("id", "event-1", "event_type", "practice_attempted")))
        );

        var first = service.startMasteryEvaluation(command, "req-mastery");
        repository.forceExpiresAt(first.jobId(), Instant.EPOCH);
        var duplicate = service.startMasteryEvaluation(command, "req-mastery-duplicate");

        assertThat(duplicate.status()).isEqualTo(Contracts.InternalAiJobResponseStatuses.FAILED);
        assertThat(duplicate.jobId()).isEqualTo(first.jobId());
        assertThat(duplicate.requestId()).isEqualTo("req-mastery");
        assertThat(duplicate.error())
                .containsEntry("code", "chat_job_expired")
                .containsEntry("task_id", first.jobId())
                .containsEntry("job_id", first.jobId())
                .containsEntry("request_id", "req-mastery");
        assertThat(publisher.commands()).hasSize(1);
        assertThat(repository.findByJobId(first.jobId()))
                .get()
                .extracting(ChatAsyncJob::status)
                .isEqualTo(ChatJobStatus.FAILED);
    }

    @Test
    void masteryEvaluationPublishFailureMarksDurableJobFailedAndDuplicateDoesNotRepublish() {
        MasteryEvaluationCommand command = new MasteryEvaluationCommand(
                "u1",
                "mastery-session",
                "computer-network",
                "评估 HTTP 掌握度",
                "mastery-client-publish-failed",
                Map.of("learning_events", List.of(Map.of("id", "event-1", "event_type", "practice_attempted")))
        );
        List<AiTaskCommand> attempts = new ArrayList<>();
        service = newService(published -> {
            attempts.add(published);
            throw new IllegalStateException("rabbitmq unavailable");
        }, 0);

        var first = service.startMasteryEvaluation(command, "req-mastery-publish-failed");
        var duplicate = service.startMasteryEvaluation(command, "req-mastery-publish-failed-duplicate");

        assertThat(first.status()).isEqualTo(Contracts.InternalAiJobResponseStatuses.FAILED);
        assertThat(first.jobId()).startsWith("mastery-evaluation-");
        assertThat(first.requestId()).isEqualTo("req-mastery-publish-failed");
        assertThat(first.retryable()).isTrue();
        assertThat(first.error())
                .containsEntry("code", "ai_task_publish_failed")
                .containsEntry("reason", "rabbitmq_publish_failed")
                .containsEntry("request_id", "req-mastery-publish-failed");
        assertThat(duplicate.status()).isEqualTo(Contracts.InternalAiJobResponseStatuses.FAILED);
        assertThat(duplicate.jobId()).isEqualTo(first.jobId());
        assertThat(duplicate.requestId()).isEqualTo("req-mastery-publish-failed");
        assertThat(attempts).hasSize(1);
        assertThat(repository.findByJobId(first.jobId()))
                .get()
                .extracting(ChatAsyncJob::status)
                .isEqualTo(ChatJobStatus.FAILED);
    }

    private static final class RecordingAiTaskPublisher implements AiTaskPublisher {
        private final List<AiTaskCommand> commands = new ArrayList<>();

        @Override
        public void publish(AiTaskCommand command) {
            commands.add(command);
        }

        List<AiTaskCommand> commands() {
            return commands;
        }
    }

    private static final class FakeKnowledgeRetrievalProvider implements KnowledgeRetrievalProvider {
        private final List<String> requests = new ArrayList<>();

        @Override
        public RetrievalContext retrieve(String userId, String notebookId, String query, int topK) {
            requests.add(userId + "|" + notebookId + "|" + query + "|" + topK);
            return new RetrievalContext(
                    notebookId,
                    List.of(new EvidenceChunk(
                            "chunk-1",
                            "notebook",
                            "doc-1",
                            "TCP 三次握手用于建立可靠连接。",
                            0.91,
                            Map.of("source", "test")
                    )),
                    Map.of("provider", "test")
            );
        }

        List<String> requests() {
            return requests;
        }
    }

    private static ChatResponse completedWorkerResponse(ChatRequest request, String requestId, String jobId, String answer) {
        return new ChatResponse(
                request.sessionId(),
                "concept",
                "explain",
                answer,
                Map.of("topic", "TCP", "thinking", answer, "steps", List.of("SYN", "SYN-ACK", "ACK")),
                List.of(),
                null,
                null,
                com.learningassistant.contracts.chat.MemoryPayload.empty(),
                Contracts.ChatResponseStatuses.COMPLETED,
                jobId,
                requestId,
                null,
                false,
                List.of(),
                List.of(),
                Map.of(),
                false,
                false,
                null,
                List.of(Map.of(
                        "stage", "inline_budget",
                        "final_response_status", Contracts.ChatResponseStatuses.COMPLETED
                )),
                "async_ai_worker",
                null,
                "notebook_plus_external",
                null,
                "deepseek-v4-pro",
                null,
                false,
                null,
                List.of(),
                12,
                "sync",
                0,
                null,
                false
        );
    }

    private static final class InMemoryChatJobRepository implements ChatJobRepository {
        private final Map<String, ChatAsyncJob> jobs = new LinkedHashMap<>();

        @Override
        public ChatJobCreateResult createIfAbsent(ChatAsyncJob job) {
            ChatAsyncJob existing = jobs.get(job.jobId());
            if (existing != null) {
                return new ChatJobCreateResult(existing, false);
            }
            ChatAsyncJob created = copy(
                    job,
                    job.status(),
                    job.finalAnswer(),
                    job.errorCode(),
                    job.errorMessage(),
                    job.route(),
                    job.result(),
                    job.error(),
                    Instant.now(),
                    Instant.now()
            );
            jobs.put(created.jobId(), created);
            return new ChatJobCreateResult(created, true);
        }

        @Override
        public Optional<ChatAsyncJob> findByJobId(String jobId) {
            return Optional.ofNullable(jobs.get(jobId));
        }

        @Override
        public Optional<ChatAsyncJob> findByUserIdAndJobId(String userId, String jobId) {
            return findByJobId(jobId).filter(job -> job.userId().equals(userId));
        }

        @Override
        public Optional<Map<String, Object>> findLatestToolTrace(String userId, String sessionId) {
            return jobs.values().stream()
                    .filter(job -> job.userId().equals(userId))
                    .filter(job -> job.sessionId().equals(sessionId))
                    .filter(job -> job.status() == ChatJobStatus.COMPLETED)
                    .filter(job -> job.result() != null && job.result().toolInvocationTrace() != null)
                    .reduce((first, second) -> second)
                    .map(job -> job.result().toolInvocationTrace())
                    .filter(trace -> !trace.isEmpty());
        }

        @Override
        public List<ChatAsyncJob> findRecentByUserId(String userId, int limit) {
            return jobs.values().stream()
                    .filter(job -> job.userId().equals(userId))
                    .sorted(java.util.Comparator.comparing(ChatAsyncJob::updatedAt).reversed())
                    .limit(limit)
                    .toList();
        }

        @Override
        public boolean markCompleted(String jobId, ChatResponse response) {
            ChatAsyncJob job = jobs.get(jobId);
            if (job == null || job.status() != ChatJobStatus.PENDING) {
                return false;
            }
            jobs.put(jobId, copy(
                    job,
                    ChatJobStatus.COMPLETED,
                    response.finalAnswer(),
                    "",
                    "",
                    job.route(),
                    response,
                    null,
                    job.createdAt(),
                    Instant.now()
            ));
            return true;
        }

        @Override
        public boolean markFailed(String jobId, Map<String, Object> error) {
            ChatAsyncJob job = jobs.get(jobId);
            if (job == null || job.status() != ChatJobStatus.PENDING) {
                return false;
            }
            jobs.put(jobId, copy(
                    job,
                    ChatJobStatus.FAILED,
                    job.finalAnswer(),
                    String.valueOf(error.getOrDefault("code", error.getOrDefault("reason", "chat_job_failed"))),
                    String.valueOf(error.getOrDefault("error", error.getOrDefault("message", ""))),
                    job.route(),
                    null,
                    error,
                    job.createdAt(),
                    Instant.now()
            ));
            return true;
        }

        void forceExpiresAt(String jobId, Instant expiresAt) {
            ChatAsyncJob job = jobs.get(jobId);
            jobs.put(jobId, new ChatAsyncJob(
                    job.jobId(),
                    job.userId(),
                    job.sessionId(),
                    job.conversationId(),
                    job.clientRequestId(),
                    job.requestId(),
                    job.traceId(),
                    job.status(),
                    job.requestPayload(),
                    job.finalAnswer(),
                    job.errorCode(),
                    job.errorMessage(),
                    job.route(),
                    job.result(),
                    job.error(),
                    expiresAt,
                    job.createdAt(),
                    Instant.now()
            ));
        }

        @Override
        public long deleteByUserIdAndSessionId(String userId, String sessionId) {
            long before = jobs.size();
            jobs.entrySet().removeIf(entry ->
                    entry.getValue().userId().equals(userId) && entry.getValue().sessionId().equals(sessionId)
            );
            return before - jobs.size();
        }

        private static ChatAsyncJob copy(
                ChatAsyncJob job,
                ChatJobStatus status,
                String finalAnswer,
                String errorCode,
                String errorMessage,
                String route,
                ChatResponse result,
                Map<String, Object> error,
                Instant createdAt,
                Instant updatedAt
        ) {
            return new ChatAsyncJob(
                    job.jobId(),
                    job.userId(),
                    job.sessionId(),
                    job.conversationId(),
                    job.clientRequestId(),
                    job.requestId(),
                    job.traceId(),
                    status,
                    job.requestPayload(),
                    finalAnswer,
                    errorCode,
                    errorMessage,
                    route,
                    result,
                    error,
                    job.expiresAt(),
                    createdAt,
                    updatedAt
            );
        }
    }
}
