package com.learningassistant.contracts.chat;

import java.util.Map;

public record ChatJobResponse(
        String status,
        String jobId,
        String requestId,
        ChatResponse response,
        Map<String, Object> error,
        boolean retryable,
        int retryAfterMs
) {
}
