package com.learningassistant.mastery.domain;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

public record LearningEvent(
        String id,
        String eventType,
        String userId,
        String subjectId,
        String knowledgePoint,
        String chapterId,
        String topicId,
        String conceptId,
        String conceptName,
        String graphRunId,
        String hashKey,
        Map<String, Object> payload,
        Instant createdAt,
        Instant masteryEvaluationRequestedAt
) {
    public LearningEvent {
        payload = payload == null ? Map.of() : new LinkedHashMap<>(payload);
    }
}
