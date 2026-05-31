package com.learningassistant.practice.infrastructure.persistence;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

interface JpaPracticeAttemptSpringRepository extends JpaRepository<JpaPracticeAttemptEntity, String> {
    Optional<JpaPracticeAttemptEntity> findByUserIdAndIdempotencyKey(String userId, String idempotencyKey);
}
