package com.learningassistant.identity.domain;

import java.util.Optional;

public interface RegisterCodeRepository {
    void save(RegisterCodeChallenge challenge);

    Optional<RegisterCodeChallenge> findLatestActiveByEmail(String email);

    void consume(String id);
}
