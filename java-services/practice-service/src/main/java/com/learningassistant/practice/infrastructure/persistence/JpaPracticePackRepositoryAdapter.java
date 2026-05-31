package com.learningassistant.practice.infrastructure.persistence;

import com.learningassistant.practice.domain.PracticePack;
import com.learningassistant.practice.domain.PracticePackRepository;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Repository;

@Repository
public class JpaPracticePackRepositoryAdapter implements PracticePackRepository {
    private final JpaPracticePackSpringRepository repository;

    public JpaPracticePackRepositoryAdapter(JpaPracticePackSpringRepository repository) {
        this.repository = repository;
    }

    @Override
    public PracticePack save(PracticePack pack) {
        try {
            return repository.saveAndFlush(JpaPracticePackEntity.fromDomain(pack)).toDomain();
        } catch (DataIntegrityViolationException exc) {
            if (pack.clientRequestId() != null && !pack.clientRequestId().isBlank()) {
                return findByUserIdAndClientRequestId(pack.userId(), pack.clientRequestId()).orElseThrow(() -> exc);
            }
            throw exc;
        }
    }

    @Override
    public Optional<PracticePack> findByUserIdAndClientRequestId(String userId, String clientRequestId) {
        return repository.findByUserIdAndClientRequestId(userId, clientRequestId).map(JpaPracticePackEntity::toDomain);
    }

    @Override
    public Optional<PracticePack> findLatestByUserId(String userId) {
        return repository.findTopByUserIdOrderByCreatedAtDesc(userId).map(JpaPracticePackEntity::toDomain);
    }

    @Override
    public Optional<PracticePack> findLatestByUserIdAndSubjectId(String userId, String subjectId) {
        return repository.findTopByUserIdAndSubjectIdOrderByCreatedAtDesc(userId, subjectId).map(JpaPracticePackEntity::toDomain);
    }
}
