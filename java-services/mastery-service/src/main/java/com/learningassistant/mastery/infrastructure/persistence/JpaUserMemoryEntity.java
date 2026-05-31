package com.learningassistant.mastery.infrastructure.persistence;

import com.learningassistant.mastery.domain.UserMemory;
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
@Table(name = "mastery_user_memory")
public class JpaUserMemoryEntity {
    @Id
    @Column(name = "user_id", nullable = false, length = 100)
    private String userId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "weak_points", nullable = false, columnDefinition = "jsonb")
    private List<String> weakPoints = new ArrayList<>();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "error_count", nullable = false, columnDefinition = "jsonb")
    private Map<String, Integer> errorCount = new LinkedHashMap<>();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "recent_topics", nullable = false, columnDefinition = "jsonb")
    private List<String> recentTopics = new ArrayList<>();

    @Column(name = "last_session", nullable = false)
    private String lastSession = "";

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    static JpaUserMemoryEntity fromDomain(UserMemory memory) {
        JpaUserMemoryEntity entity = new JpaUserMemoryEntity();
        entity.userId = memory.userId();
        entity.weakPoints = new ArrayList<>(memory.weakPoints());
        entity.errorCount = new LinkedHashMap<>(memory.errorCount());
        entity.recentTopics = new ArrayList<>(memory.recentTopics());
        entity.lastSession = memory.lastSession();
        entity.updatedAt = memory.updatedAt();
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

    UserMemory toDomain() {
        return new UserMemory(
                userId,
                weakPoints == null ? List.of() : weakPoints,
                errorCount == null ? Map.of() : errorCount,
                recentTopics == null ? List.of() : recentTopics,
                lastSession,
                updatedAt
        );
    }
}
