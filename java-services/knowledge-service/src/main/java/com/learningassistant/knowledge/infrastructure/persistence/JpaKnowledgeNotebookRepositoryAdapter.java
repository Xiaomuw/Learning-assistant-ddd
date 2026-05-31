package com.learningassistant.knowledge.infrastructure.persistence;

import com.learningassistant.knowledge.domain.KnowledgeNotebook;
import com.learningassistant.knowledge.domain.KnowledgeNotebookRepository;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public class JpaKnowledgeNotebookRepositoryAdapter implements KnowledgeNotebookRepository {
    private final JpaKnowledgeNotebookSpringRepository repository;

    public JpaKnowledgeNotebookRepositoryAdapter(JpaKnowledgeNotebookSpringRepository repository) {
        this.repository = repository;
    }

    @Override
    public List<KnowledgeNotebook> listVisibleToUser(String userId) {
        return repository.findByOwnerUserIdOrSystemDefaultOrderByCreatedAtAsc(userId, true).stream()
                .map(JpaKnowledgeNotebookEntity::toDomain)
                .toList();
    }

    @Override
    public Optional<KnowledgeNotebook> findVisibleToUser(String userId, String notebookId) {
        return repository.findById(notebookId)
                .map(JpaKnowledgeNotebookEntity::toDomain)
                .filter(notebook -> notebook.systemDefault() || notebook.ownerUserId().equals(userId));
    }

    @Override
    public KnowledgeNotebook save(KnowledgeNotebook notebook) {
        return repository.save(JpaKnowledgeNotebookEntity.fromDomain(notebook)).toDomain();
    }

    @Override
    public void delete(String notebookId) {
        repository.deleteById(notebookId);
    }
}
