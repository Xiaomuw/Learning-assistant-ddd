package com.learningassistant.conversation.application;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record ChatSessionView(
        String id,
        String userId,
        String subjectId,
        String title,
        List<Map<String, Object>> messages,
        List<Map<String, Object>> latestQuiz,
        Map<String, Object> sessionMemory,
        Instant createdAt,
        Instant updatedAt
) {
}
