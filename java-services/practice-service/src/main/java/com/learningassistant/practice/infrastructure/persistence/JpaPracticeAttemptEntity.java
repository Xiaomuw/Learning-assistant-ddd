package com.learningassistant.practice.infrastructure.persistence;

import com.learningassistant.practice.domain.PracticeAttempt;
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
@Table(name = "practice_attempts")
public class JpaPracticeAttemptEntity {
    @Id
    @Column(nullable = false, length = 100)
    private String id;

    @Column(name = "user_id", nullable = false, length = 100)
    private String userId;

    @Column(name = "session_id", nullable = false, length = 100)
    private String sessionId = "";

    @Column(name = "subject_id", nullable = false, length = 100)
    private String subjectId;

    @Column(name = "question_id", nullable = false, length = 160)
    private String questionId = "";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "question_snapshot", nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> questionSnapshot = new LinkedHashMap<>();

    @Column(name = "selected_option", nullable = false, length = 8)
    private String selectedOption;

    @Column(name = "correct_option", nullable = false, length = 8)
    private String correctOption;

    @Column(name = "is_correct", nullable = false)
    private boolean correct;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "result_json", nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> resultJson = new LinkedHashMap<>();

    @Column(name = "idempotency_key", nullable = false, length = 200)
    private String idempotencyKey;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    static JpaPracticeAttemptEntity fromDomain(PracticeAttempt attempt) {
        JpaPracticeAttemptEntity entity = new JpaPracticeAttemptEntity();
        entity.id = attempt.id();
        entity.userId = attempt.userId();
        entity.sessionId = attempt.sessionId();
        entity.subjectId = attempt.subjectId();
        entity.questionId = attempt.questionId();
        entity.questionSnapshot = new LinkedHashMap<>(attempt.questionSnapshot());
        entity.selectedOption = attempt.selectedOption();
        entity.correctOption = attempt.correctOption();
        entity.correct = attempt.correct();
        entity.resultJson = new LinkedHashMap<>(attempt.result());
        entity.idempotencyKey = attempt.idempotencyKey();
        entity.createdAt = attempt.createdAt();
        return entity;
    }

    @PrePersist
    void prePersist() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    PracticeAttempt toDomain() {
        return new PracticeAttempt(
                id,
                userId,
                sessionId,
                subjectId,
                questionId,
                questionSnapshot == null ? Map.of() : questionSnapshot,
                selectedOption,
                correctOption,
                correct,
                resultJson == null ? Map.of() : resultJson,
                idempotencyKey,
                createdAt
        );
    }
}
