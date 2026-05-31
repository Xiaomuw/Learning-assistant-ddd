package com.learningassistant.knowledge.application;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public interface VectorSearchProvider {
    VectorSearchResult search(String notebookId, String userId, String query, int topK);

    record VectorSearchResult(String notebookId, List<VectorChunk> chunks, Map<String, Object> metadata) {
        public VectorSearchResult {
            notebookId = text(notebookId);
            chunks = chunks == null ? List.of() : List.copyOf(chunks);
            metadata = metadata == null ? Map.of() : new LinkedHashMap<>(metadata);
        }

        public static VectorSearchResult empty(String notebookId) {
            return new VectorSearchResult(notebookId, List.of(), Map.of());
        }
    }

    record VectorChunk(
            String id,
            String sourceType,
            String sourceId,
            String text,
            double score,
            Map<String, Object> metadata
    ) {
        public VectorChunk {
            id = VectorSearchProvider.text(id);
            sourceType = VectorSearchProvider.text(sourceType);
            sourceId = VectorSearchProvider.text(sourceId);
            text = VectorSearchProvider.text(text);
            metadata = metadata == null ? Map.of() : new LinkedHashMap<>(metadata);
        }
    }

    private static String text(Object value) {
        return String.valueOf(value == null ? "" : value).trim();
    }
}
