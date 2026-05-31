package com.learningassistant.contracts.chat;

import java.util.List;
import java.util.Map;

public record MemoryPayload(
        List<String> weakPoints,
        Map<String, Integer> errorCount,
        List<String> recentTopics,
        String lastSession
) {
    public static MemoryPayload empty() {
        return new MemoryPayload(List.of(), Map.of(), List.of(), "");
    }
}
