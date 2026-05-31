package com.learningassistant.identity.infrastructure.persistence;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

interface JpaIdentityUserSpringRepository extends JpaRepository<JpaIdentityUserEntity, String> {
    Optional<JpaIdentityUserEntity> findByEmail(String email);

    Optional<JpaIdentityUserEntity> findByWechatOpenid(String wechatOpenid);
}
