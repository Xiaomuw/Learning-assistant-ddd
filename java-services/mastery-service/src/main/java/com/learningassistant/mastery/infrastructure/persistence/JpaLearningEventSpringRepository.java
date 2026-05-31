package com.learningassistant.mastery.infrastructure.persistence;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface JpaLearningEventSpringRepository extends JpaRepository<JpaLearningEventEntity, String> {
    Optional<JpaLearningEventEntity> findByUserIdAndHashKey(String userId, String hashKey);

    @Query("""
            select event from JpaLearningEventEntity event
            where event.masteryEvaluationRequestedAt is null
              and (:userId = '' or event.userId = :userId)
              and (:subjectId = '' or event.subjectId = :subjectId)
            order by event.createdAt asc
            """)
    List<JpaLearningEventEntity> findPendingMasteryEvaluation(
            @Param("userId") String userId,
            @Param("subjectId") String subjectId,
            Pageable pageable
    );

    @Modifying
    @Query("update JpaLearningEventEntity event set event.masteryEvaluationRequestedAt = :requestedAt where event.id in :eventIds and event.masteryEvaluationRequestedAt is null")
    int markMasteryEvaluationRequested(
            @Param("eventIds") Collection<String> eventIds,
            @Param("requestedAt") Instant requestedAt
    );
}
