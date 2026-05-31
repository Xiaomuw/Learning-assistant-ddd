package com.learningassistant.conversation.interfaces.api;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.chat.ChatJobResponse;
import com.learningassistant.contracts.generated.Contracts.ConversationTraceResponse;
import com.learningassistant.contracts.generated.Contracts.InternalAiJobResponse;
import com.learningassistant.contracts.generated.Contracts.MasteryEvaluationRequest;
import com.learningassistant.conversation.application.ChatApplicationService;
import com.learningassistant.conversation.application.MasteryEvaluationCommand;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/conversation")
public class InternalConversationController {
    private final ChatApplicationService chatApplicationService;
    private final ObjectMapper objectMapper;

    public InternalConversationController(ChatApplicationService chatApplicationService, ObjectMapper objectMapper) {
        this.chatApplicationService = chatApplicationService;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/sessions/{session_id}/trace")
    public ConversationTraceResponse getConversationTrace(
            @PathVariable("session_id") String sessionId,
            @RequestParam("user_id") String userId
    ) {
        return toConversationTraceResponse(chatApplicationService.getLatestTrace(userId, sessionId));
    }

    @PostMapping("/mastery-evaluations")
    public InternalAiJobResponse startMasteryEvaluation(
            @Valid @RequestBody MasteryEvaluationRequest request,
            @RequestHeader(name = "X-Request-ID", required = false) String requestId
    ) {
        ChatJobResponse response = chatApplicationService.startMasteryEvaluation(
                toCommand(request),
                chatApplicationService.newRequestId(requestId)
        );
        return toInternalResponse(response);
    }

    private MasteryEvaluationCommand toCommand(MasteryEvaluationRequest request) {
        if (request == null || text(request.userId()).isBlank()) {
            throw new IllegalArgumentException("user_id 不能为空");
        }
        String effectiveNotebookId = text(request.notebookId()).isBlank() ? request.subjectId() : request.notebookId();
        return new MasteryEvaluationCommand(
                request.userId(),
                request.sessionId(),
                effectiveNotebookId,
                request.question(),
                request.clientRequestId(),
                request.payload() == null ? Map.of() : request.payload()
        );
    }

    private InternalAiJobResponse toInternalResponse(ChatJobResponse response) {
        return new InternalAiJobResponse(
                response.error(),
                response.jobId(),
                response.requestId(),
                response.response() == null
                        ? null
                        : objectMapper.convertValue(response.response(), new TypeReference<Map<String, Object>>() {}),
                response.retryAfterMs(),
                response.retryable(),
                response.status()
        );
    }

    private ConversationTraceResponse toConversationTraceResponse(Map<String, Object> traceEnvelope) {
        Map<String, Object> envelope = traceEnvelope == null ? Map.of() : traceEnvelope;
        return new ConversationTraceResponse(
                Boolean.TRUE.equals(envelope.get("has_trace")),
                text(envelope.get("session_id")),
                mapValue(envelope.get("tool_invocation_trace")),
                text(envelope.get("user_id"))
        );
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> mapValue(Object value) {
        return value instanceof Map<?, ?> ? new LinkedHashMap<>((Map<String, Object>) value) : Map.of();
    }

    private String text(Object value) {
        return String.valueOf(value == null ? "" : value).trim();
    }
}
