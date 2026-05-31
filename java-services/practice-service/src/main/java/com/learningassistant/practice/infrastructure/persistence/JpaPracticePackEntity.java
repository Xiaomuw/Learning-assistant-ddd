package com.learningassistant.practice.infrastructure.persistence;

import com.learningassistant.practice.domain.PracticePack;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "practice_packs")
public class JpaPracticePackEntity {
    @Id
    @Column(nullable = false, length = 100)
    private String id;

    @Column(name = "user_id", nullable = false, length = 100)
    private String userId;

    @Column(name = "session_id", nullable = false, length = 100)
    private String sessionId = "";

    @Column(name = "subject_id", nullable = false, length = 100)
    private String subjectId;

    @Column(name = "request_text", nullable = false)
    private String requestText = "";

    @Column(name = "client_request_id", length = 160)
    private String clientRequestId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "quiz_request", nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> quizRequest = new LinkedHashMap<>();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private List<Map<String, Object>> items = new ArrayList<>();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "generation_status", nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> generationStatus = new LinkedHashMap<>();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private List<Map<String, Object>> errors = new ArrayList<>();

    @Column(nullable = false)
    private String message = "";

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    static JpaPracticePackEntity fromDomain(PracticePack pack) {
        JpaPracticePackEntity entity = new JpaPracticePackEntity();
        entity.id = pack.id();
        entity.userId = pack.userId();
        entity.sessionId = pack.sessionId();
        entity.subjectId = pack.subjectId();
        entity.requestText = pack.requestText();
        entity.clientRequestId = pack.clientRequestId();
        entity.quizRequest = new LinkedHashMap<>(pack.quizRequest());
        entity.items = new ArrayList<>(pack.items());
        entity.generationStatus = new LinkedHashMap<>(pack.generationStatus());
        entity.errors = new ArrayList<>(pack.errors());
        entity.message = pack.message();
        entity.createdAt = pack.createdAt();
        entity.updatedAt = pack.updatedAt();
        return entity;
    }

    @PrePersist
    void prePersist() {
        Instant now = Instant.now();
        if (createdAt == null) {
            createdAt = now;
        }
        updatedAt = now;
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = Instant.now();
    }

    PracticePack toDomain() {
        return new PracticePack(
                id,
                userId,
                sessionId,
                subjectId,
                requestText,
                clientRequestId,
                quizRequest == null ? Map.of() : quizRequest,
                items == null ? List.of() : items,
                generationStatus == null ? Map.of() : generationStatus,
                errors == null ? List.of() : errors,
                message,
                createdAt,
                updatedAt
        );
    }
}
