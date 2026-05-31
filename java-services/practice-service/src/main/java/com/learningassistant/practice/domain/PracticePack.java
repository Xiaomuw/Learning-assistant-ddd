package com.learningassistant.practice.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record PracticePack(
        String id,
        String userId,
        String sessionId,
        String subjectId,
        String requestText,
        String clientRequestId,
        Map<String, Object> quizRequest,
        List<Map<String, Object>> items,
        Map<String, Object> generationStatus,
        List<Map<String, Object>> errors,
        String message,
        Instant createdAt,
        Instant updatedAt
) {
}
