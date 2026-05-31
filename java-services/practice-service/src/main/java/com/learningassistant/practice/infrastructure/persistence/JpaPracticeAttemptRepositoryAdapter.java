package com.learningassistant.practice.infrastructure.persistence;

import com.learningassistant.practice.domain.PracticeAttempt;
import com.learningassistant.practice.domain.PracticeAttemptRepository;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Repository;

@Repository
public class JpaPracticeAttemptRepositoryAdapter implements PracticeAttemptRepository {
    private final JpaPracticeAttemptSpringRepository repository;

    public JpaPracticeAttemptRepositoryAdapter(JpaPracticeAttemptSpringRepository repository) {
        this.repository = repository;
    }

    @Override
    public PracticeAttempt save(PracticeAttempt attempt) {
        try {
            return repository.saveAndFlush(JpaPracticeAttemptEntity.fromDomain(attempt)).toDomain();
        } catch (DataIntegrityViolationException exc) {
            return findByUserIdAndIdempotencyKey(attempt.userId(), attempt.idempotencyKey()).orElseThrow(() -> exc);
        }
    }

    @Override
    public Optional<PracticeAttempt> findByUserIdAndIdempotencyKey(String userId, String idempotencyKey) {
        return repository.findByUserIdAndIdempotencyKey(userId, idempotencyKey).map(JpaPracticeAttemptEntity::toDomain);
    }
}
