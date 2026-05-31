package com.learningassistant.conversation.infrastructure.persistence;

import java.util.List;
import java.util.Optional;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface JpaChatJobSpringRepository extends JpaRepository<JpaChatJobEntity, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select job from JpaChatJobEntity job where job.jobId = :jobId")
    Optional<JpaChatJobEntity> findByJobIdForUpdate(@Param("jobId") String jobId);

    Optional<JpaChatJobEntity> findByUserIdAndJobId(String userId, String jobId);

    Optional<JpaChatJobEntity> findTopByUserIdAndSessionIdAndStatusOrderByUpdatedAtDesc(
            String userId,
            String sessionId,
            String status
    );

    List<JpaChatJobEntity> findTop100ByUserIdOrderByUpdatedAtDesc(String userId);

    long deleteByUserIdAndSessionId(String userId, String sessionId);
}
