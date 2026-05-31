package com.learningassistant.conversation.domain;

import com.learningassistant.contracts.chat.ChatRequest;
import com.learningassistant.contracts.chat.ChatResponse;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

public record ChatAsyncJob(
        String jobId,
        String userId,
        String sessionId,
        String conversationId,
        String clientRequestId,
        String requestId,
        String traceId,
        ChatJobStatus status,
        Map<String, Object> requestPayload,
        String finalAnswer,
        String errorCode,
        String errorMessage,
        String route,
        ChatResponse result,
        Map<String, Object> error,
        Instant expiresAt,
        Instant createdAt,
        Instant updatedAt
) {
    private static final String DEFAULT_NOTEBOOK_ID = "data-structure";

    public static ChatAsyncJob pending(
            String jobId,
            ChatRequest request,
            String requestId,
            Map<String, Object> requestPayload,
            Instant expiresAt
    ) {
        Map<String, Object> durablePayload = durableRequestPayload(request, requestPayload);
        return new ChatAsyncJob(
                jobId,
                request.userId(),
                request.sessionId(),
                request.sessionId(),
                request.clientRequestId(),
                requestId,
                requestId,
                ChatJobStatus.PENDING,
                durablePayload,
                "",
                "",
                "",
                durableRoute(durablePayload),
                null,
                null,
                expiresAt,
                null,
                null
        );
    }

    private static Map<String, Object> durableRequestPayload(ChatRequest request, Map<String, Object> requestPayload) {
        Map<String, Object> payload = new LinkedHashMap<>();
        if (requestPayload != null) {
            payload.putAll(requestPayload);
        }
        String notebookId = request.notebookId();
        if (notebookId.isBlank()) {
            notebookId = DEFAULT_NOTEBOOK_ID;
        }
        payload.put("user_id", request.userId());
        payload.put("session_id", request.sessionId());
        payload.put("subject_id", notebookId);
        payload.put("notebook_id", notebookId);
        payload.putIfAbsent("question", request.question());
        payload.putIfAbsent("client_request_id", request.clientRequestId() == null ? "" : request.clientRequestId());
        return payload;
    }

    private static String durableRoute(Map<String, Object> payload) {
        Object route = payload.get("route");
        return route == null ? "" : String.valueOf(route).trim();
    }
}
