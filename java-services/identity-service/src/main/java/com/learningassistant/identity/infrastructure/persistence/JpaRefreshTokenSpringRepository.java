package com.learningassistant.identity.infrastructure.persistence;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

interface JpaRefreshTokenSpringRepository extends JpaRepository<JpaRefreshTokenEntity, String> {
    List<JpaRefreshTokenEntity> findByUserIdAndRevokedAtIsNull(String userId);
}
