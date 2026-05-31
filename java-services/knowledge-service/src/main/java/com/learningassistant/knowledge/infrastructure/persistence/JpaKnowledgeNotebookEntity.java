package com.learningassistant.knowledge.infrastructure.persistence;

import com.learningassistant.knowledge.domain.KnowledgeNotebook;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "knowledge_notebooks")
public class JpaKnowledgeNotebookEntity {
    @Id
    @Column(nullable = false, length = 100)
    private String id;

    @Column(name = "owner_user_id", nullable = false, length = 100)
    private String ownerUserId = "";

    @Column(nullable = false, length = 120)
    private String name;

    @Column(nullable = false, length = 32)
    private String icon = "";

    @Column(nullable = false)
    private String description = "";

    @Column(name = "system_default", nullable = false)
    private boolean systemDefault;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    static JpaKnowledgeNotebookEntity fromDomain(KnowledgeNotebook notebook) {
        JpaKnowledgeNotebookEntity entity = new JpaKnowledgeNotebookEntity();
        entity.id = notebook.id();
        entity.ownerUserId = notebook.ownerUserId();
        entity.name = notebook.name();
        entity.icon = notebook.icon();
        entity.description = notebook.description();
        entity.systemDefault = notebook.systemDefault();
        entity.createdAt = notebook.createdAt();
        entity.updatedAt = notebook.updatedAt();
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

    KnowledgeNotebook toDomain() {
        return new KnowledgeNotebook(
                id,
                ownerUserId,
                name,
                icon,
                description,
                systemDefault,
                createdAt,
                updatedAt
        );
    }
}
