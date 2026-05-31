package com.learningassistant.knowledge.infrastructure.persistence;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

interface JpaKnowledgeNotebookSpringRepository extends JpaRepository<JpaKnowledgeNotebookEntity, String> {
    List<JpaKnowledgeNotebookEntity> findByOwnerUserIdOrSystemDefaultOrderByCreatedAtAsc(String ownerUserId, boolean systemDefault);
}
