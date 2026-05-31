package com.learningassistant.conversation.domain;

import com.learningassistant.contracts.chat.ChatResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface ChatJobRepository {
    ChatJobCreateResult createIfAbsent(ChatAsyncJob job);

    Optional<ChatAsyncJob> findByJobId(String jobId);

    Optional<ChatAsyncJob> findByUserIdAndJobId(String userId, String jobId);

    Optional<Map<String, Object>> findLatestToolTrace(String userId, String sessionId);

    List<ChatAsyncJob> findRecentByUserId(String userId, int limit);

    boolean markCompleted(String jobId, ChatResponse response);

    boolean markFailed(String jobId, Map<String, Object> error);

    long deleteByUserIdAndSessionId(String userId, String sessionId);
}
