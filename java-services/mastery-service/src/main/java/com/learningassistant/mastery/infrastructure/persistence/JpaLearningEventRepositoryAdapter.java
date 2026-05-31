package com.learningassistant.mastery.infrastructure.persistence;

import com.learningassistant.mastery.domain.LearningEvent;
import com.learningassistant.mastery.domain.LearningEventRepository;
import java.time.Instant;
import java.util.List;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;

@Repository
public class JpaLearningEventRepositoryAdapter implements LearningEventRepository {
    private final JpaLearningEventSpringRepository springRepository;

    public JpaLearningEventRepositoryAdapter(JpaLearningEventSpringRepository springRepository) {
        this.springRepository = springRepository;
    }

    @Override
    public boolean appendIfAbsent(LearningEvent event) {
        if (!event.hashKey().isBlank() && springRepository.findByUserIdAndHashKey(event.userId(), event.hashKey()).isPresent()) {
            return false;
        }
        try {
            springRepository.saveAndFlush(JpaLearningEventEntity.fromDomain(event));
            return true;
        } catch (DataIntegrityViolationException exc) {
            return false;
        }
    }

    @Override
    public List<LearningEvent> listPendingMasteryEvaluation(int limit) {
        return listPendingMasteryEvaluation("", "", limit);
    }

    @Override
    public List<LearningEvent> listPendingMasteryEvaluation(String userId, String subjectId, int limit) {
        int boundedLimit = Math.max(1, Math.min(limit <= 0 ? 100 : limit, 500));
        String normalizedUserId = userId == null ? "" : userId.trim();
        String normalizedSubjectId = subjectId == null ? "" : subjectId.trim();
        return springRepository
                .findPendingMasteryEvaluation(normalizedUserId, normalizedSubjectId, PageRequest.of(0, boundedLimit))
                .stream()
                .map(JpaLearningEventEntity::toDomain)
                .toList();
    }

    @Override
    public void markMasteryEvaluationRequested(List<String> eventIds, Instant requestedAt) {
        List<String> ids = (eventIds == null ? List.<String>of() : eventIds)
                .stream()
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList();
        if (!ids.isEmpty()) {
            springRepository.markMasteryEvaluationRequested(ids, requestedAt == null ? Instant.now() : requestedAt);
        }
    }
}
