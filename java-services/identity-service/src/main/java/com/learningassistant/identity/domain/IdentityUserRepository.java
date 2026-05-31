package com.learningassistant.identity.domain;

import java.util.Optional;

public interface IdentityUserRepository {
    Optional<IdentityUser> findById(String id);

    Optional<IdentityUser> findByEmail(String email);

    Optional<IdentityUser> findByWechatOpenid(String openid);

    IdentityUser save(IdentityUser user);

    void touchLastLogin(String userId);
}
