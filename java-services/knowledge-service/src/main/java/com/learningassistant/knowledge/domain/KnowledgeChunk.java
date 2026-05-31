package com.learningassistant.knowledge.domain;

import com.learningassistant.contracts.generated.Contracts;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

public record KnowledgeChunk(
        String id,
        String notebookId,
        String sourceType,
        String sourceId,
        String vectorId,
        String embeddingStatus,
        String embeddingModel,
        Instant embeddedAt,
        String text,
        double score,
        Map<String, Object> metadata
) {
    public KnowledgeChunk(
            String id,
            String notebookId,
            String sourceType,
            String sourceId,
            String text,
            double score,
            Map<String, Object> metadata
    ) {
        this(id, notebookId, sourceType, sourceId, "", Contracts.EmbeddingChunkStatuses.PENDING, "", null, text, score, metadata);
    }

    public KnowledgeChunk {
        id = normalizeText(id);
        notebookId = normalizeText(notebookId);
        sourceType = normalizeText(sourceType);
        sourceId = normalizeText(sourceId);
        vectorId = normalizeText(vectorId);
        embeddingStatus = normalizeText(embeddingStatus).isBlank()
                ? Contracts.EmbeddingChunkStatuses.PENDING
                : normalizeText(embeddingStatus);
        embeddingModel = normalizeText(embeddingModel);
        text = normalizeText(text);
        metadata = metadata == null ? Map.of() : new LinkedHashMap<>(metadata);
    }

    private static String normalizeText(Object value) {
        return String.valueOf(value == null ? "" : value).trim();
    }
}
