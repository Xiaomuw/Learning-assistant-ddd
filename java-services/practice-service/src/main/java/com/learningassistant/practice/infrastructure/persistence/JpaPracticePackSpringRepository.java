package com.learningassistant.practice.infrastructure.persistence;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

interface JpaPracticePackSpringRepository extends JpaRepository<JpaPracticePackEntity, String> {
    Optional<JpaPracticePackEntity> findByUserIdAndClientRequestId(String userId, String clientRequestId);

    Optional<JpaPracticePackEntity> findTopByUserIdOrderByCreatedAtDesc(String userId);

    Optional<JpaPracticePackEntity> findTopByUserIdAndSubjectIdOrderByCreatedAtDesc(String userId, String subjectId);
}
