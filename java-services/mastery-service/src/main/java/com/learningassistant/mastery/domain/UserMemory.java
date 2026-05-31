package com.learningassistant.mastery.domain;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record UserMemory(
        String userId,
        List<String> weakPoints,
        Map<String, Integer> errorCount,
        List<String> recentTopics,
        String lastSession,
        Instant updatedAt
) {
    public UserMemory {
        weakPoints = weakPoints == null ? List.of() : List.copyOf(weakPoints);
        errorCount = errorCount == null ? Map.of() : new LinkedHashMap<>(errorCount);
        recentTopics = recentTopics == null ? List.of() : List.copyOf(recentTopics);
        lastSession = lastSession == null ? "" : lastSession;
    }

    public static UserMemory empty(String userId) {
        return new UserMemory(userId, List.of(), Map.of(), List.of(), "", null);
    }
}
