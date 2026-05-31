package com.learningassistant.mastery.infrastructure.persistence;

import com.learningassistant.mastery.domain.LearningEvent;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "mastery_learning_events")
public class JpaLearningEventEntity {
    @Id
    @Column(nullable = false, length = 120)
    private String id;

    @Column(name = "event_type", nullable = false, length = 120)
    private String eventType;

    @Column(name = "user_id", nullable = false, length = 100)
    private String userId;

    @Column(name = "subject_id", nullable = false, length = 100)
    private String subjectId;

    @Column(name = "knowledge_point", nullable = false)
    private String knowledgePoint = "";

    @Column(name = "chapter_id", nullable = false, length = 160)
    private String chapterId = "";

    @Column(name = "topic_id", nullable = false, length = 160)
    private String topicId = "";

    @Column(name = "concept_id", nullable = false, length = 160)
    private String conceptId = "";

    @Column(name = "concept_name", nullable = false)
    private String conceptName = "";

    @Column(name = "graph_run_id", nullable = false, length = 160)
    private String graphRunId = "";

    @Column(name = "hash_key", length = 200)
    private String hashKey;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> payload = new LinkedHashMap<>();

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "mastery_evaluation_requested_at")
    private Instant masteryEvaluationRequestedAt;

    static JpaLearningEventEntity fromDomain(LearningEvent event) {
        JpaLearningEventEntity entity = new JpaLearningEventEntity();
        entity.id = event.id();
        entity.eventType = event.eventType();
        entity.userId = event.userId();
        entity.subjectId = event.subjectId();
        entity.knowledgePoint = event.knowledgePoint();
        entity.chapterId = event.chapterId();
        entity.topicId = event.topicId();
        entity.conceptId = event.conceptId();
        entity.conceptName = event.conceptName();
        entity.graphRunId = event.graphRunId();
        entity.hashKey = event.hashKey().isBlank() ? null : event.hashKey();
        entity.payload = new LinkedHashMap<>(event.payload());
        entity.createdAt = event.createdAt();
        entity.masteryEvaluationRequestedAt = event.masteryEvaluationRequestedAt();
        return entity;
    }

    @PrePersist
    void prePersist() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    LearningEvent toDomain() {
        return new LearningEvent(
                id,
                eventType,
                userId,
                subjectId,
                knowledgePoint,
                chapterId,
                topicId,
                conceptId,
                conceptName,
                graphRunId,
                hashKey == null ? "" : hashKey,
                payload == null ? Map.of() : payload,
                createdAt,
                masteryEvaluationRequestedAt
        );
    }
}
