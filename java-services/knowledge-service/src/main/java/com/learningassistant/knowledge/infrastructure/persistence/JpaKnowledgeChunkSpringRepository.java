package com.learningassistant.knowledge.infrastructure.persistence;

import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface JpaKnowledgeChunkSpringRepository extends JpaRepository<JpaKnowledgeChunkEntity, String> {
    long countByNotebookId(String notebookId);

    long countByNotebookIdAndSourceType(String notebookId, String sourceType);

    long countByNotebookIdAndSourceTypeNotAndSourceIdStartingWith(String notebookId, String sourceType, String sourceIdPrefix);

    long countByNotebookIdAndEmbeddingStatusAndSourceType(String notebookId, String embeddingStatus, String sourceType);

    long countByNotebookIdAndEmbeddingStatusAndSourceTypeNotAndSourceIdStartingWith(
            String notebookId,
            String embeddingStatus,
            String sourceType,
            String sourceIdPrefix
    );

    @Query("""
            select count(chunk) from JpaKnowledgeChunkEntity chunk
            where chunk.notebookId = :notebookId
              and chunk.sourceType = :sourceType
              and (chunk.sourceType = 'notebook' or (:userPrefix <> '' and chunk.sourceId like concat(:userPrefix, '%')))
            """)
    long countVisibleBySourceType(
            @Param("notebookId") String notebookId,
            @Param("userPrefix") String userPrefix,
            @Param("sourceType") String sourceType
    );

    @Query("""
            select count(chunk) from JpaKnowledgeChunkEntity chunk
            where chunk.notebookId = :notebookId
              and chunk.sourceType = :sourceType
              and chunk.embeddingStatus = :embeddingStatus
              and (chunk.sourceType = 'notebook' or (:userPrefix <> '' and chunk.sourceId like concat(:userPrefix, '%')))
            """)
    long countVisibleBySourceTypeAndEmbeddingStatus(
            @Param("notebookId") String notebookId,
            @Param("userPrefix") String userPrefix,
            @Param("sourceType") String sourceType,
            @Param("embeddingStatus") String embeddingStatus
    );

    void deleteByNotebookIdAndSourceTypeAndSourceId(String notebookId, String sourceType, String sourceId);

    List<JpaKnowledgeChunkEntity> findByEmbeddingStatusNotOrderByIdAsc(String embeddingStatus, Pageable pageable);

    List<JpaKnowledgeChunkEntity> findByNotebookIdAndEmbeddingStatusNotOrderByIdAsc(
            String notebookId,
            String embeddingStatus,
            Pageable pageable
    );

    @Query("""
            select chunk from JpaKnowledgeChunkEntity chunk
            where chunk.notebookId = :notebookId
              and (:query = '' or lower(chunk.contentText) like lower(concat('%', :query, '%')))
              and (chunk.sourceType = 'notebook' or (:userPrefix <> '' and chunk.sourceId like concat(:userPrefix, '%')))
            order by chunk.score desc, chunk.id asc
            """)
    List<JpaKnowledgeChunkEntity> searchVisible(
            @Param("notebookId") String notebookId,
            @Param("userPrefix") String userPrefix,
            @Param("query") String query,
            Pageable pageable
    );
}
