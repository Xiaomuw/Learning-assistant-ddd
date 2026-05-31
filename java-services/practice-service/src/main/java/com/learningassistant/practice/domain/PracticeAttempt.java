package com.learningassistant.practice.domain;

import java.time.Instant;
import java.util.Map;

public record PracticeAttempt(
        String id,
        String userId,
        String sessionId,
        String subjectId,
        String questionId,
        Map<String, Object> questionSnapshot,
        String selectedOption,
        String correctOption,
        boolean correct,
        Map<String, Object> result,
        String idempotencyKey,
        Instant createdAt
) {
}
