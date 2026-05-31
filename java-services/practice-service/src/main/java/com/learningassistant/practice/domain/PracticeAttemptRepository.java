package com.learningassistant.practice.domain;

import java.util.Optional;

public interface PracticeAttemptRepository {
    PracticeAttempt save(PracticeAttempt attempt);

    Optional<PracticeAttempt> findByUserIdAndIdempotencyKey(String userId, String idempotencyKey);
}
