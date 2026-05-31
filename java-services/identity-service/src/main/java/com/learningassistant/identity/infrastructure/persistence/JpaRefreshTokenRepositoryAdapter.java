package com.learningassistant.identity.infrastructure.persistence;

import com.learningassistant.identity.domain.RefreshTokenRepository;
import com.learningassistant.identity.domain.RefreshTokenSession;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public class JpaRefreshTokenRepositoryAdapter implements RefreshTokenRepository {
    private final JpaRefreshTokenSpringRepository repository;

    public JpaRefreshTokenRepositoryAdapter(JpaRefreshTokenSpringRepository repository) {
        this.repository = repository;
    }

    @Override
    public void save(RefreshTokenSession session) {
        repository.save(JpaRefreshTokenEntity.fromDomain(session));
    }

    @Override
    public Optional<RefreshTokenSession> findByTokenJti(String tokenJti) {
        return repository.findById(tokenJti).map(JpaRefreshTokenEntity::toDomain);
    }

    @Override
    public void revokeByTokenJti(String tokenJti, Instant revokedAt) {
        repository.findById(tokenJti).ifPresent(entity -> {
            entity.revoke(revokedAt);
            repository.save(entity);
        });
    }

    @Override
    public void revokeAllForUser(String userId, Instant revokedAt) {
        for (JpaRefreshTokenEntity entity : repository.findByUserIdAndRevokedAtIsNull(userId)) {
            entity.revoke(revokedAt);
            repository.save(entity);
        }
    }
}
