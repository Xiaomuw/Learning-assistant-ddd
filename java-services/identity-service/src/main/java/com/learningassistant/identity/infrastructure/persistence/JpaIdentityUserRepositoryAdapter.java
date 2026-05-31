package com.learningassistant.identity.infrastructure.persistence;

import com.learningassistant.identity.domain.IdentityUser;
import com.learningassistant.identity.domain.IdentityUserRepository;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public class JpaIdentityUserRepositoryAdapter implements IdentityUserRepository {
    private final JpaIdentityUserSpringRepository repository;

    public JpaIdentityUserRepositoryAdapter(JpaIdentityUserSpringRepository repository) {
        this.repository = repository;
    }

    @Override
    public Optional<IdentityUser> findById(String id) {
        return repository.findById(id).map(JpaIdentityUserEntity::toDomain);
    }

    @Override
    public Optional<IdentityUser> findByEmail(String email) {
        return repository.findByEmail(email).map(JpaIdentityUserEntity::toDomain);
    }

    @Override
    public Optional<IdentityUser> findByWechatOpenid(String openid) {
        return repository.findByWechatOpenid(openid).map(JpaIdentityUserEntity::toDomain);
    }

    @Override
    public IdentityUser save(IdentityUser user) {
        return repository.save(JpaIdentityUserEntity.fromDomain(user)).toDomain();
    }

    @Override
    public void touchLastLogin(String userId) {
        repository.findById(userId).ifPresent(entity -> {
            entity.touchLastLogin();
            repository.save(entity);
        });
    }
}
