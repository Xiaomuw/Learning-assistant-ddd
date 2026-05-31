package com.learningassistant.knowledge.infrastructure.persistence;

import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.knowledge.domain.KnowledgeChunk;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "kb_chunk")
public class JpaKnowledgeChunkEntity {
    @Id
    @Column(nullable = false, length = 120)
    private String id;

    @Column(name = "notebook_id", nullable = false, length = 100)
    private String notebookId;

    @Column(name = "source_type", nullable = false, length = 40)
    private String sourceType = "notebook";

    @Column(name = "source_id", nullable = false, length = 512)
    private String sourceId = "";

    @Column(name = "vector_id", nullable = false, length = 240)
    private String vectorId = "";

    @Column(name = "embedding_status", nullable = false, length = 30)
    private String embeddingStatus = Contracts.EmbeddingChunkStatuses.PENDING;

    @Column(name = "embedding_model", nullable = false, length = 160)
    private String embeddingModel = "";

    @Column(name = "embedded_at")
    private Instant embeddedAt;

    @Column(name = "content_text", nullable = false)
    private String contentText;

    @Column(nullable = false)
    private double score;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> metadata = new LinkedHashMap<>();

    static JpaKnowledgeChunkEntity fromDomain(KnowledgeChunk chunk) {
        JpaKnowledgeChunkEntity entity = new JpaKnowledgeChunkEntity();
        entity.id = chunk.id();
        entity.notebookId = chunk.notebookId();
        entity.sourceType = chunk.sourceType();
        entity.sourceId = chunk.sourceId();
        entity.vectorId = chunk.vectorId();
        entity.embeddingStatus = chunk.embeddingStatus();
        entity.embeddingModel = chunk.embeddingModel();
        entity.embeddedAt = chunk.embeddedAt();
        entity.contentText = chunk.text();
        entity.score = chunk.score();
        entity.metadata = new LinkedHashMap<>(chunk.metadata());
        return entity;
    }

    KnowledgeChunk toDomain() {
        return new KnowledgeChunk(
                id,
                notebookId,
                sourceType,
                sourceId,
                vectorId,
                embeddingStatus,
                embeddingModel,
                embeddedAt,
                contentText,
                score,
                metadata == null ? Map.of() : metadata
        );
    }

    void markEmbeddingReady(String vectorId, String embeddingModel, Map<String, Object> metadataUpdates) {
        this.vectorId = text(vectorId);
        this.embeddingStatus = Contracts.EmbeddingChunkStatuses.READY;
        this.embeddingModel = text(embeddingModel);
        this.embeddedAt = Instant.now();
        Map<String, Object> updatedMetadata = new LinkedHashMap<>(metadata == null ? Map.of() : metadata);
        if (metadataUpdates != null) {
            updatedMetadata.putAll(metadataUpdates);
        }
        updatedMetadata.put("vector_id", this.vectorId);
        updatedMetadata.put("embedding_status", this.embeddingStatus);
        if (!this.embeddingModel.isBlank()) {
            updatedMetadata.put("embedding_model", this.embeddingModel);
        }
        this.metadata = updatedMetadata;
    }

    private String text(Object value) {
        return String.valueOf(value == null ? "" : value).trim();
    }
}
