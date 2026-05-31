package com.learningassistant.conversation.infrastructure.persistence;

import com.learningassistant.contracts.chat.ChatResponse;
import com.learningassistant.conversation.domain.ChatAsyncJob;
import com.learningassistant.conversation.domain.ChatJobStatus;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "chat_async_jobs")
public class JpaChatJobEntity {
    @Id
    @Column(name = "job_id", nullable = false, length = 100)
    private String jobId;

    @Column(name = "user_id", nullable = false, length = 100)
    private String userId;

    @Column(name = "session_id", nullable = false, length = 100)
    private String sessionId;

    @Column(name = "conversation_id", nullable = false, length = 100)
    private String conversationId;

    @Column(name = "client_request_id", length = 160)
    private String clientRequestId;

    @Column(name = "request_id", nullable = false, length = 100)
    private String requestId;

    @Column(name = "trace_id", nullable = false, length = 160)
    private String traceId;

    @Column(nullable = false, length = 30)
    private String status;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "request_payload", nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> requestPayload = new LinkedHashMap<>();

    @Column(name = "final_answer", nullable = false)
    private String finalAnswer = "";

    @Column(name = "error_code", nullable = false, length = 120)
    private String errorCode = "";

    @Column(name = "error_message", nullable = false)
    private String errorMessage = "";

    @Column(nullable = false, length = 60)
    private String route = "";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "result_json", columnDefinition = "jsonb")
    private Map<String, Object> resultJson;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "error_json", columnDefinition = "jsonb")
    private Map<String, Object> errorJson;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public static JpaChatJobEntity fromDomain(ChatAsyncJob job) {
        JpaChatJobEntity entity = new JpaChatJobEntity();
        entity.jobId = job.jobId();
        entity.userId = job.userId();
        entity.sessionId = job.sessionId();
        entity.conversationId = job.conversationId();
        entity.clientRequestId = job.clientRequestId();
        entity.requestId = job.requestId();
        entity.traceId = job.traceId();
        entity.status = job.status().wireValue();
        entity.requestPayload = new LinkedHashMap<>(job.requestPayload());
        entity.finalAnswer = job.finalAnswer();
        entity.errorCode = job.errorCode();
        entity.errorMessage = job.errorMessage();
        entity.route = job.route();
        entity.expiresAt = job.expiresAt();
        return entity;
    }

    @PrePersist
    void prePersist() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void preUpdate() {
        this.updatedAt = Instant.now();
    }

    ChatAsyncJob toDomain(ObjectMapper objectMapper) {
        ChatResponse response = resultJson == null ? null : objectMapper.convertValue(resultJson, ChatResponse.class);
        return new ChatAsyncJob(
                jobId,
                userId,
                sessionId,
                conversationId,
                clientRequestId,
                requestId,
                traceId,
                ChatJobStatus.fromWireValue(status),
                requestPayload == null ? Map.of() : requestPayload,
                finalAnswer,
                errorCode,
                errorMessage,
                route,
                response,
                errorJson,
                expiresAt,
                createdAt,
                updatedAt
        );
    }

    boolean isPending() {
        return ChatJobStatus.PENDING.wireValue().equals(status);
    }

    void complete(ChatResponse response, ObjectMapper objectMapper) {
        this.status = ChatJobStatus.COMPLETED.wireValue();
        this.resultJson = objectMapper.convertValue(response, new TypeReference<Map<String, Object>>() {});
        this.errorJson = null;
        this.finalAnswer = response.finalAnswer();
        this.errorCode = "";
        this.errorMessage = "";
    }

    void fail(Map<String, Object> error) {
        this.status = ChatJobStatus.FAILED.wireValue();
        this.errorJson = new LinkedHashMap<>(error);
        this.errorCode = String.valueOf(error.getOrDefault("code", error.getOrDefault("reason", "chat_job_failed")));
        this.errorMessage = String.valueOf(error.getOrDefault("error", error.getOrDefault("message", "")));
    }
}
