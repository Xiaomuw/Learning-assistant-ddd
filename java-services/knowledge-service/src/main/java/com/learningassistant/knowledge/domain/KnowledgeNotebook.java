package com.learningassistant.knowledge.domain;

import java.time.Instant;

public record KnowledgeNotebook(
        String id,
        String ownerUserId,
        String name,
        String icon,
        String description,
        boolean systemDefault,
        Instant createdAt,
        Instant updatedAt
) {
}
