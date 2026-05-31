package com.learningassistant.conversation.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.learningassistant.contracts.chat.ChatRequest;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ChatAsyncJobTest {
    @Test
    void pendingAnchorsDurableRequestPayloadIdentityToRequest() {
        ChatRequest request = new ChatRequest(
                "durable-user",
                "durable-session",
                "解释 HTTP",
                "computer-network",
                false,
                false,
                "client-1"
        );

        ChatAsyncJob job = ChatAsyncJob.pending(
                "job-1",
                request,
                "req-1",
                Map.of(
                        "route", "QA_GRAPH",
                        "user_id", "forged-user",
                        "session_id", "forged-session",
                        "subject_id", "wrong-subject",
                        "notebook_id", "wrong-notebook"
                ),
                Instant.parse("2026-01-01T00:00:00Z")
        );

        assertThat(job.requestPayload())
                .containsEntry("route", "QA_GRAPH")
                .containsEntry("user_id", "durable-user")
                .containsEntry("session_id", "durable-session")
                .containsEntry("subject_id", "computer-network")
                .containsEntry("notebook_id", "computer-network")
                .containsEntry("question", "解释 HTTP")
                .containsEntry("client_request_id", "client-1");
        assertThat(job.route()).isEqualTo("QA_GRAPH");
    }
}
