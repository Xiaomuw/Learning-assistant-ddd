package com.learningassistant.knowledge.domain;

import java.util.List;
import java.util.Optional;

public interface KnowledgeNotebookRepository {
    List<KnowledgeNotebook> listVisibleToUser(String userId);

    Optional<KnowledgeNotebook> findVisibleToUser(String userId, String notebookId);

    KnowledgeNotebook save(KnowledgeNotebook notebook);

    void delete(String notebookId);
}
