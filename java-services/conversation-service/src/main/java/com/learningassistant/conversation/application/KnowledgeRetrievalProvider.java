package com.learningassistant.conversation.application;

import java.util.List;
import java.util.Map;

public interface KnowledgeRetrievalProvider {
    RetrievalContext retrieve(String userId, String notebookId, String query, int topK);

    record RetrievalContext(String notebookId, List<EvidenceChunk> chunks, Map<String, Object> metadata) {
        public RetrievalContext {
            notebookId = text(notebookId);
            chunks = chunks == null ? List.of() : List.copyOf(chunks);
            metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
        }

        public static RetrievalContext empty(String notebookId) {
            return new RetrievalContext(notebookId, List.of(), Map.of());
        }

        public Map<String, Object> toPayload() {
            return Map.of(
                    "notebook_id", KnowledgeRetrievalProvider.text(notebookId),
                    "chunks", chunks.stream().map(EvidenceChunk::toPayload).toList(),
                    "metadata", metadata
            );
        }
    }

    record EvidenceChunk(
            String id,
            String sourceType,
            String sourceId,
            String text,
            double score,
            Map<String, Object> metadata
    ) {
        public EvidenceChunk {
            id = KnowledgeRetrievalProvider.text(id);
            sourceType = KnowledgeRetrievalProvider.text(sourceType);
            sourceId = KnowledgeRetrievalProvider.text(sourceId);
            text = KnowledgeRetrievalProvider.text(text);
            metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
        }

        public Map<String, Object> toPayload() {
            return Map.of(
                    "id", id,
                    "source_type", sourceType,
                    "source_id", sourceId,
                    "text", text,
                    "score", score,
                    "metadata", metadata
            );
        }
    }

    private static String text(Object value) {
        return String.valueOf(value == null ? "" : value).trim();
    }
}
