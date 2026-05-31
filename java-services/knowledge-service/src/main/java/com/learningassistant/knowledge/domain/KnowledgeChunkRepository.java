package com.learningassistant.knowledge.domain;

import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface KnowledgeChunkRepository {
    long countByNotebookId(String notebookId);

    long countSystemChunksByNotebookId(String notebookId);

    long countPersonalChunksByNotebookIdAndUserId(String notebookId, String userId);

    long countEmbeddingReadyVisibleChunks(String notebookId, String userId);

    long countVisibleChunksBySourceType(String notebookId, String userId, String sourceType);

    long countEmbeddingReadyVisibleChunksBySourceType(String notebookId, String userId, String sourceType);

    List<KnowledgeChunk> searchVisible(String notebookId, String userId, String query, int topK);

    List<KnowledgeChunk> listPendingEmbeddingChunks(String notebookId, int limit);

    void replaceSourceChunks(String notebookId, String sourceType, String sourceId, List<KnowledgeChunk> chunks);

    Optional<KnowledgeChunk> markEmbeddingReady(String chunkId, String vectorId, String embeddingModel, Map<String, Object> metadata);
}
