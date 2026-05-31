package com.learningassistant.knowledge.infrastructure.persistence;

import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.knowledge.domain.KnowledgeChunk;
import com.learningassistant.knowledge.domain.KnowledgeChunkRepository;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JpaKnowledgeChunkRepositoryAdapter implements KnowledgeChunkRepository {
    private final JpaKnowledgeChunkSpringRepository repository;

    public JpaKnowledgeChunkRepositoryAdapter(JpaKnowledgeChunkSpringRepository repository) {
        this.repository = repository;
    }

    @Override
    public long countByNotebookId(String notebookId) {
        return repository.countByNotebookId(notebookId);
    }

    @Override
    public long countSystemChunksByNotebookId(String notebookId) {
        return repository.countByNotebookIdAndSourceType(notebookId, "notebook");
    }

    @Override
    public long countPersonalChunksByNotebookIdAndUserId(String notebookId, String userId) {
        String normalizedUserId = text(userId);
        if (normalizedUserId.isBlank()) {
            return 0;
        }
        return repository.countByNotebookIdAndSourceTypeNotAndSourceIdStartingWith(notebookId, "notebook", normalizedUserId + ":");
    }

    @Override
    public long countEmbeddingReadyVisibleChunks(String notebookId, String userId) {
        String normalizedUserId = text(userId);
        long sharedReady = repository.countByNotebookIdAndEmbeddingStatusAndSourceType(
                notebookId,
                Contracts.EmbeddingChunkStatuses.READY,
                "notebook"
        );
        if (normalizedUserId.isBlank()) {
            return sharedReady;
        }
        return sharedReady + repository.countByNotebookIdAndEmbeddingStatusAndSourceTypeNotAndSourceIdStartingWith(
                notebookId,
                Contracts.EmbeddingChunkStatuses.READY,
                "notebook",
                normalizedUserId + ":"
        );
    }

    @Override
    public long countVisibleChunksBySourceType(String notebookId, String userId, String sourceType) {
        return repository.countVisibleBySourceType(notebookId, userPrefix(userId), text(sourceType));
    }

    @Override
    public long countEmbeddingReadyVisibleChunksBySourceType(String notebookId, String userId, String sourceType) {
        return repository.countVisibleBySourceTypeAndEmbeddingStatus(
                notebookId,
                userPrefix(userId),
                text(sourceType),
                Contracts.EmbeddingChunkStatuses.READY
        );
    }

    @Override
    public List<KnowledgeChunk> searchVisible(String notebookId, String userId, String query, int topK) {
        String userPrefix = text(userId).isBlank() ? "" : text(userId) + ":";
        return repository.searchVisible(
                        notebookId,
                        userPrefix,
                        query == null ? "" : query,
                        PageRequest.of(0, Math.max(1, topK))
                )
                .stream()
                .map(JpaKnowledgeChunkEntity::toDomain)
                .toList();
    }

    @Override
    public List<KnowledgeChunk> listPendingEmbeddingChunks(String notebookId, int limit) {
        int boundedLimit = Math.max(1, Math.min(limit <= 0 ? 100 : limit, 500));
        List<JpaKnowledgeChunkEntity> chunks = text(notebookId).isBlank()
                ? repository.findByEmbeddingStatusNotOrderByIdAsc(
                        Contracts.EmbeddingChunkStatuses.READY,
                        PageRequest.of(0, boundedLimit)
                )
                : repository.findByNotebookIdAndEmbeddingStatusNotOrderByIdAsc(
                        text(notebookId),
                        Contracts.EmbeddingChunkStatuses.READY,
                        PageRequest.of(0, boundedLimit)
                );
        return chunks.stream()
                .map(JpaKnowledgeChunkEntity::toDomain)
                .toList();
    }

    @Override
    @Transactional
    public void replaceSourceChunks(String notebookId, String sourceType, String sourceId, List<KnowledgeChunk> chunks) {
        repository.deleteByNotebookIdAndSourceTypeAndSourceId(notebookId, sourceType, sourceId);
        repository.saveAll((chunks == null ? List.<KnowledgeChunk>of() : chunks).stream()
                .map(JpaKnowledgeChunkEntity::fromDomain)
                .toList());
    }

    @Override
    @Transactional
    public Optional<KnowledgeChunk> markEmbeddingReady(
            String chunkId,
            String vectorId,
            String embeddingModel,
            Map<String, Object> metadata
    ) {
        return repository.findById(chunkId)
                .map(entity -> {
                    entity.markEmbeddingReady(vectorId, embeddingModel, metadata);
                    return repository.save(entity).toDomain();
                });
    }

    private String text(Object value) {
        return String.valueOf(value == null ? "" : value).trim();
    }

    private String userPrefix(Object value) {
        String normalized = text(value);
        return normalized.isBlank() ? "" : normalized + ":";
    }
}
