package com.learningassistant.identity.infrastructure.persistence;

import com.learningassistant.identity.domain.RegisterCodeChallenge;
import com.learningassistant.identity.domain.RegisterCodeRepository;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public class JpaRegisterCodeRepositoryAdapter implements RegisterCodeRepository {
    private final JpaRegisterCodeSpringRepository repository;

    public JpaRegisterCodeRepositoryAdapter(JpaRegisterCodeSpringRepository repository) {
        this.repository = repository;
    }

    @Override
    public void save(RegisterCodeChallenge challenge) {
        repository.save(JpaRegisterCodeEntity.fromDomain(challenge));
    }

    @Override
    public Optional<RegisterCodeChallenge> findLatestActiveByEmail(String email) {
        return repository.findTopByEmailAndConsumedAtIsNullOrderByCreatedAtDesc(email)
                .map(JpaRegisterCodeEntity::toDomain);
    }

    @Override
    public void consume(String id) {
        repository.findById(id).ifPresent(entity -> {
            entity.consume();
            repository.save(entity);
        });
    }
}
