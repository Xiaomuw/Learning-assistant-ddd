package com.learningassistant.conversation.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.chat.ChatRequest;
import com.learningassistant.contracts.chat.ChatResponse;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.conversation.domain.ChatAsyncJob;
import com.learningassistant.conversation.domain.ChatJobStatus;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JpaChatJobEntityTest {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void completeKeepsDurableBoundaryRouteColumnSeparateFromPublicResponseRoute() {
        ChatRequest request = new ChatRequest(
                "u1",
                "s1",
                "给我出一道栈的练习题",
                "data-structure",
                false,
                false,
                "client-practice"
        );
        ChatAsyncJob pending = ChatAsyncJob.pending(
                "job-practice",
                request,
                "req-practice",
                Map.of("route", "PRACTICE_GENERATION"),
                Instant.now().plusSeconds(60)
        );
        JpaChatJobEntity entity = JpaChatJobEntity.fromDomain(pending);
        ChatResponse response = new ChatResponse(
                request.sessionId(),
                Contracts.ChatResponseQuestionTypes.PRACTICE_GENERATION,
                Contracts.ChatResponseRoutes.PRACTICE,
                "已生成新的练习题。",
                Map.of("topic", "练习题"),
                List.of(),
                null,
                null,
                null,
                Contracts.ChatResponseStatuses.COMPLETED,
                pending.jobId(),
                pending.requestId(),
                null,
                false,
                List.of(),
                List.of(),
                Map.of(),
                false,
                false,
                null,
                List.of(),
                "async_ai_worker",
                null,
                "open_tools",
                null,
                null,
                null,
                false,
                null,
                List.of(),
                null,
                "sync",
                0,
                null,
                false
        );

        entity.complete(response, objectMapper);
        ChatAsyncJob completed = entity.toDomain(objectMapper);

        assertThat(completed.status()).isEqualTo(ChatJobStatus.COMPLETED);
        assertThat(completed.route()).isEqualTo("PRACTICE_GENERATION");
        assertThat(completed.result().route()).isEqualTo(Contracts.ChatResponseRoutes.PRACTICE);
    }
}
