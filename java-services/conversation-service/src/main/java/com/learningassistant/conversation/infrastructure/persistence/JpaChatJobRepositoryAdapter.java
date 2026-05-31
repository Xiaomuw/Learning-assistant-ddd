package com.learningassistant.conversation.infrastructure.persistence;

import com.learningassistant.contracts.chat.ChatResponse;
import com.learningassistant.conversation.domain.ChatAsyncJob;
import com.learningassistant.conversation.domain.ChatJobCreateResult;
import com.learningassistant.conversation.domain.ChatJobRepository;
import com.learningassistant.conversation.domain.ChatJobStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JpaChatJobRepositoryAdapter implements ChatJobRepository {
    private final JpaChatJobSpringRepository repository;
    private final ObjectMapper objectMapper;

    public JpaChatJobRepositoryAdapter(JpaChatJobSpringRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    @Override
    public ChatJobCreateResult createIfAbsent(ChatAsyncJob job) {
        Optional<JpaChatJobEntity> existing = repository.findById(job.jobId());
        if (existing.isPresent()) {
            return new ChatJobCreateResult(existing.get().toDomain(objectMapper), false);
        }
        try {
            ChatAsyncJob created = repository.saveAndFlush(JpaChatJobEntity.fromDomain(job)).toDomain(objectMapper);
            return new ChatJobCreateResult(created, true);
        } catch (DataIntegrityViolationException exc) {
            return repository.findById(job.jobId())
                    .map(entity -> new ChatJobCreateResult(entity.toDomain(objectMapper), false))
                    .orElseThrow(() -> exc);
        }
    }

    @Override
    public Optional<ChatAsyncJob> findByJobId(String jobId) {
        return repository.findById(jobId).map(entity -> entity.toDomain(objectMapper));
    }

    @Override
    public Optional<ChatAsyncJob> findByUserIdAndJobId(String userId, String jobId) {
        return repository.findByUserIdAndJobId(userId, jobId).map(entity -> entity.toDomain(objectMapper));
    }

    @Override
    public Optional<Map<String, Object>> findLatestToolTrace(String userId, String sessionId) {
        return repository.findTopByUserIdAndSessionIdAndStatusOrderByUpdatedAtDesc(
                        userId,
                        sessionId,
                        ChatJobStatus.COMPLETED.wireValue()
                )
                .map(this::toolTraceFromEntity)
                .filter(trace -> !trace.isEmpty());
    }

    @Override
    public List<ChatAsyncJob> findRecentByUserId(String userId, int limit) {
        return repository.findTop100ByUserIdOrderByUpdatedAtDesc(userId).stream()
                .limit(Math.max(1, Math.min(100, limit)))
                .map(entity -> entity.toDomain(objectMapper))
                .toList();
    }

    @Override
    @Transactional
    public boolean markCompleted(String jobId, ChatResponse response) {
        return repository.findByJobIdForUpdate(jobId)
                .filter(JpaChatJobEntity::isPending)
                .map(entity -> {
                    entity.complete(response, objectMapper);
                    repository.save(entity);
                    return true;
                })
                .orElse(false);
    }

    @Override
    @Transactional
    public boolean markFailed(String jobId, Map<String, Object> error) {
        return repository.findByJobIdForUpdate(jobId)
                .filter(JpaChatJobEntity::isPending)
                .map(entity -> {
                    entity.fail(error);
                    repository.save(entity);
                    return true;
                })
                .orElse(false);
    }

    @Override
    public long deleteByUserIdAndSessionId(String userId, String sessionId) {
        return repository.deleteByUserIdAndSessionId(userId, sessionId);
    }

    private Map<String, Object> toolTraceFromEntity(JpaChatJobEntity entity) {
        ChatResponse response = entity.toDomain(objectMapper).result();
        if (response == null || response.toolInvocationTrace() == null) {
            return Map.of();
        }
        return response.toolInvocationTrace();
    }
}
