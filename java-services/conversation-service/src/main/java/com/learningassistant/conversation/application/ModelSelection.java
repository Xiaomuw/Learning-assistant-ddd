package com.learningassistant.conversation.application;

import java.util.Map;

public record ModelSelection(String chatModel, String source, Map<String, Object> metadata) {
    public ModelSelection {
        chatModel = chatModel == null ? "" : chatModel.trim();
        source = source == null ? "" : source.trim();
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }
}
