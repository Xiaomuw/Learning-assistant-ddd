package com.learningassistant.conversation.interfaces.api;

import com.learningassistant.contracts.ai.SourcePolicy;
import com.learningassistant.contracts.chat.ChatRequest;
import com.learningassistant.contracts.chat.ChatResponse;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.conversation.application.ChatApplicationService;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api")
public class ChatController {
    private final ChatApplicationService chatApplicationService;
    private final AuthenticatedUserGuard authenticatedUserGuard;

    public ChatController(ChatApplicationService chatApplicationService, AuthenticatedUserGuard authenticatedUserGuard) {
        this.chatApplicationService = chatApplicationService;
        this.authenticatedUserGuard = authenticatedUserGuard;
    }

    @PostMapping(path = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chat(
            @Valid @RequestBody Contracts.ChatRequest contractRequest,
            @RequestHeader(name = "X-Request-ID", required = false) String requestId,
            @RequestHeader(name = "X-Client-Request-ID", required = false) String clientRequestId,
            @RequestHeader(name = "X-Source-Policy", required = false) String sourcePolicy,
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId
    ) throws IOException {
        ChatRequest request = ConversationContractMapper.toApplicationRequest(contractRequest, clientRequestId);
        authenticatedUserGuard.requireMatchingUser(authenticatedUserId, request);
        String normalizedRequestId = chatApplicationService.newRequestId(requestId);
        ChatResponse response = chatApplicationService.chatSync(
                request,
                normalizedRequestId,
                SourcePolicy.fromWireValue(sourcePolicy)
        );
        String sessionId = response.sessionId() == null || response.sessionId().isBlank()
                ? request.sessionId()
                : response.sessionId();
        SseEmitter emitter = new SseEmitter(0L);
        emitter.send(SseEmitter.event().name("status").data(statusEvent(response, sessionId)));
        emitter.send(SseEmitter.event().name("routing").data(Map.of(
                "question_type", response.questionType(),
                "route", response.route(),
                "session_id", sessionId
        )));
        emitter.send(SseEmitter.event().name("retrieval").data(retrievalEvent(response, sessionId)));
        if (Contracts.ChatResponseStatuses.FAILED.equals(response.status())) {
            emitter.send(SseEmitter.event().name("error").data(errorEvent(response, sessionId)));
            emitter.complete();
            return emitter;
        }
        Map<String, Object> answerDeltaEvent = new LinkedHashMap<>();
        answerDeltaEvent.put("delta", response.finalAnswer() == null ? "" : response.finalAnswer());
        answerDeltaEvent.put("streaming_mode", syntheticAnswerDeltaMode(response));
        answerDeltaEvent.put("is_synthetic_delta", true);
        answerDeltaEvent.put("is_final", true);
        answerDeltaEvent.put("session_id", sessionId);
        answerDeltaEvent.put("request_id", response.requestId());
        emitter.send(SseEmitter.event().name("answer_delta").data(answerDeltaEvent));
        Map<String, Object> explanationEvent = new LinkedHashMap<>();
        explanationEvent.put("final_answer", response.finalAnswer());
        explanationEvent.put("explanation", response.explanation());
        explanationEvent.put("status", response.status());
        explanationEvent.put("job_id", response.jobId());
        explanationEvent.put("request_id", response.requestId());
        explanationEvent.put("retry_after_ms", response.retryAfterMs());
        explanationEvent.put("retryable", response.retryable());
        explanationEvent.put("session_id", sessionId);
        explanationEvent.put("execution_mode", response.executionMode());
        explanationEvent.put("reasoning_summary", response.reasoningSummary());
        explanationEvent.put("source_usage", response.sourceUsage());
        explanationEvent.put("selected_model_profile", response.selectedModelProfile());
        explanationEvent.put("primary_model_id", response.primaryModelId());
        explanationEvent.put("fallback_model_id", response.fallbackModelId());
        explanationEvent.put("fallback_used", response.fallbackUsed());
        explanationEvent.put("fallback_reason", response.fallbackReason());
        explanationEvent.put("model_attempts", response.modelAttempts() == null ? List.of() : response.modelAttempts());
        explanationEvent.put("model_latency_ms", response.modelLatencyMs());
        explanationEvent.put("streaming_mode", response.streamingMode());
        explanationEvent.put("streaming_token_count", response.streamingTokenCount());
        explanationEvent.put("streaming_degraded_reason", response.streamingDegradedReason());
        explanationEvent.put("degraded", response.degraded());
        explanationEvent.put("tool_calls", response.toolCalls() == null ? List.of() : response.toolCalls());
        explanationEvent.put(
                "external_tool_calls",
                response.externalToolCalls() == null ? List.of() : response.externalToolCalls()
        );
        explanationEvent.put(
                "tool_invocation_trace",
                response.toolInvocationTrace() == null ? Map.of() : response.toolInvocationTrace()
        );
        explanationEvent.put("web_search_attempted", response.webSearchAttempted());
        explanationEvent.put("web_search_used", response.webSearchUsed());
        explanationEvent.put("web_search_error", response.webSearchError());
        explanationEvent.put("trace_records", response.traceRecords() == null ? List.of() : response.traceRecords());
        emitter.send(SseEmitter.event().name("explanation").data(explanationEvent));
        emitter.send(SseEmitter.event().name("quiz").data(quizEvent(response, sessionId)));
        emitter.send(SseEmitter.event().name("memory").data(memoryEvent(response, sessionId)));
        emitter.send(SseEmitter.event().name("done").data(Map.of("message", "处理完成")));
        emitter.complete();
        return emitter;
    }

    private String syntheticAnswerDeltaMode(ChatResponse response) {
        String streamingMode = response.streamingMode() == null ? "" : response.streamingMode().trim();
        if (streamingMode.isBlank() || "token".equalsIgnoreCase(streamingMode)) {
            return "node";
        }
        return streamingMode;
    }

    private Map<String, Object> statusEvent(ChatResponse response, String sessionId) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("message", "已接入 Java conversation-service。");
        event.put("session_id", sessionId);
        event.put("status", response.status());
        event.put("request_id", response.requestId());
        if (Contracts.ChatResponseStatuses.PENDING.equals(response.status())) {
            event.put("stream_stage", "chat_async_job");
            event.put("stage_label", "云托管后台处理");
            event.put("detail", "后台任务已创建，客户端可按 retry_after_ms 轮询。");
            event.put("job_id", response.jobId());
            event.put("retry_after_ms", response.retryAfterMs());
            event.put("retryable", response.retryable());
            event.put("streaming_mode", response.streamingMode());
        }
        return event;
    }

    private Map<String, Object> retrievalEvent(ChatResponse response, String sessionId) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("session_id", sessionId);
        event.put("source_usage", response.sourceUsage());
        event.put("web_search_attempted", response.webSearchAttempted());
        event.put("web_search_used", response.webSearchUsed());
        event.put("web_search_error", response.webSearchError());
        event.put("tool_calls", response.toolCalls() == null ? List.of() : response.toolCalls());
        event.put("external_tool_calls", response.externalToolCalls() == null ? List.of() : response.externalToolCalls());
        event.put("trace_records", response.traceRecords() == null ? List.of() : response.traceRecords());
        return event;
    }

    private Map<String, Object> errorEvent(ChatResponse response, String sessionId) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("session_id", sessionId);
        event.put("status", response.status());
        event.put("error", response.finalAnswer() == null ? "聊天任务失败。" : response.finalAnswer());
        event.put("reason", response.streamingDegradedReason() == null ? "chat_response_failed" : response.streamingDegradedReason());
        event.put("retryable", response.retryable() != null && response.retryable());
        event.put("retry_after_ms", response.retryAfterMs());
        event.put("job_id", response.jobId());
        event.put("request_id", response.requestId());
        event.put("question_type", response.questionType());
        event.put("route", response.route());
        return event;
    }

    private Map<String, Object> quizEvent(ChatResponse response, String sessionId) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("session_id", sessionId);
        event.put("quiz_items", response.quizItems() == null ? List.of() : response.quizItems());
        event.put("quiz_request", response.quizRequest());
        event.put("quiz_clarification", response.quizClarification());
        return event;
    }

    private Map<String, Object> memoryEvent(ChatResponse response, String sessionId) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("session_id", sessionId);
        if (response.memory() == null) {
            event.put("weak_points", List.of());
            event.put("error_count", Map.of());
            event.put("recent_topics", List.of());
            event.put("last_session", "");
            return event;
        }
        event.put("weak_points", response.memory().weakPoints() == null ? List.of() : response.memory().weakPoints());
        event.put("error_count", response.memory().errorCount() == null ? Map.of() : response.memory().errorCount());
        event.put("recent_topics", response.memory().recentTopics() == null ? List.of() : response.memory().recentTopics());
        event.put("last_session", response.memory().lastSession() == null ? "" : response.memory().lastSession());
        return event;
    }

    @PostMapping("/chat/sync")
    public Contracts.ChatResponse chatSync(
            @Valid @RequestBody Contracts.ChatRequest contractRequest,
            @RequestHeader(name = "X-Request-ID", required = false) String requestId,
            @RequestHeader(name = "X-Client-Request-ID", required = false) String clientRequestId,
            @RequestHeader(name = "X-Source-Policy", required = false) String sourcePolicy,
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId
    ) {
        ChatRequest request = ConversationContractMapper.toApplicationRequest(contractRequest, clientRequestId);
        authenticatedUserGuard.requireMatchingUser(authenticatedUserId, request);
        return ConversationContractMapper.chatResponse(chatApplicationService.chatSync(
                request,
                chatApplicationService.newRequestId(requestId),
                SourcePolicy.fromWireValue(sourcePolicy)
        ));
    }

    @GetMapping("/chat/jobs/{job_id}")
    public Contracts.ChatJobResponse getChatJob(
            @PathVariable("job_id") String jobId,
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String userId
    ) {
        return ConversationContractMapper.chatJobResponse(
                chatApplicationService.getJob(authenticatedUserGuard.requireAuthenticatedUser(userId), jobId)
        );
    }

    @PostMapping("/chat/jobs/{job_id}/poll")
    public Contracts.ChatJobResponse pollChatJob(
            @PathVariable("job_id") String jobId,
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String userId
    ) {
        return ConversationContractMapper.chatJobResponse(
                chatApplicationService.getJob(authenticatedUserGuard.requireAuthenticatedUser(userId), jobId)
        );
    }

    @GetMapping("/users/{user_id}/sessions")
    public List<Contracts.ChatSession> listSessions(
            @PathVariable("user_id") String userId,
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId
    ) {
        authenticatedUserGuard.requireMatchingUserId(authenticatedUserId, userId);
        return chatApplicationService.listSessions(userId)
                .stream()
                .map(ConversationContractMapper::chatSession)
                .toList();
    }

    @DeleteMapping("/users/{user_id}/sessions/{session_id}")
    public Contracts.MessageResponse deleteSession(
            @PathVariable("user_id") String userId,
            @PathVariable("session_id") String sessionId,
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId
    ) {
        authenticatedUserGuard.requireMatchingUserId(authenticatedUserId, userId);
        return ConversationContractMapper.messageResponse(chatApplicationService.deleteSession(userId, sessionId));
    }
}
