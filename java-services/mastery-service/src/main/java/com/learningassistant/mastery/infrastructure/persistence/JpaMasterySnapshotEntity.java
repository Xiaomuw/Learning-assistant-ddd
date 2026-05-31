package com.learningassistant.mastery.infrastructure.persistence;

import com.learningassistant.mastery.domain.MasterySnapshot;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "mastery_snapshots")
public class JpaMasterySnapshotEntity {
    @Id
    @Column(nullable = false, length = 96)
    private String id;

    @Column(name = "user_id", nullable = false, length = 100)
    private String userId;

    @Column(name = "subject_id", nullable = false, length = 100)
    private String subjectId;

    @Column(name = "knowledge_point", nullable = false)
    private String knowledgePoint;

    @Column(name = "chapter_id", nullable = false, length = 160)
    private String chapterId = "";

    @Column(name = "topic_id", nullable = false, length = 160)
    private String topicId = "";

    @Column(name = "concept_id", nullable = false, length = 160)
    private String conceptId = "";

    @Column(name = "concept_name", nullable = false)
    private String conceptName = "";

    @Column(name = "concept_mapping_status", nullable = false, length = 60)
    private String conceptMappingStatus = "";

    @Column(name = "exposure_count", nullable = false)
    private int exposureCount;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "correct_count", nullable = false)
    private int correctCount;

    @Column(name = "wrong_count", nullable = false)
    private int wrongCount;

    @Column(name = "mastery_score", nullable = false)
    private double masteryScore;

    @Column(name = "mastery_level", nullable = false, length = 40)
    private String masteryLevel = "weak";

    @Column(name = "last_seen_at")
    private Instant lastSeenAt;

    @Column(name = "last_practiced_at")
    private Instant lastPracticedAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    static JpaMasterySnapshotEntity fromDomain(MasterySnapshot snapshot) {
        JpaMasterySnapshotEntity entity = new JpaMasterySnapshotEntity();
        entity.id = snapshot.id();
        entity.userId = snapshot.userId();
        entity.subjectId = snapshot.subjectId();
        entity.knowledgePoint = snapshot.knowledgePoint();
        entity.chapterId = snapshot.chapterId();
        entity.topicId = snapshot.topicId();
        entity.conceptId = snapshot.conceptId();
        entity.conceptName = snapshot.conceptName();
        entity.conceptMappingStatus = snapshot.conceptMappingStatus();
        entity.exposureCount = snapshot.exposureCount();
        entity.attemptCount = snapshot.attemptCount();
        entity.correctCount = snapshot.correctCount();
        entity.wrongCount = snapshot.wrongCount();
        entity.masteryScore = snapshot.masteryScore();
        entity.masteryLevel = snapshot.masteryLevel();
        entity.lastSeenAt = snapshot.lastSeenAt();
        entity.lastPracticedAt = snapshot.lastPracticedAt();
        entity.updatedAt = snapshot.updatedAt();
        return entity;
    }

    @PrePersist
    void prePersist() {
        if (updatedAt == null) {
            updatedAt = Instant.now();
        }
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = Instant.now();
    }

    MasterySnapshot toDomain() {
        return new MasterySnapshot(
                id,
                userId,
                subjectId,
                knowledgePoint,
                chapterId,
                topicId,
                conceptId,
                conceptName,
                conceptMappingStatus,
                exposureCount,
                attemptCount,
                correctCount,
                wrongCount,
                masteryScore,
                masteryLevel,
                lastSeenAt,
                lastPracticedAt,
                updatedAt
        );
    }
}
