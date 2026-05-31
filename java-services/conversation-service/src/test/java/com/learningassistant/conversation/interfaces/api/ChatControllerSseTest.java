package com.learningassistant.conversation.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.learningassistant.contracts.ai.SourcePolicy;
import com.learningassistant.contracts.chat.ChatRequest;
import com.learningassistant.contracts.chat.ChatResponse;
import com.learningassistant.contracts.chat.MemoryPayload;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.conversation.application.ChatApplicationService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@WebMvcTest(ChatController.class)
class ChatControllerSseTest {
    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private ChatApplicationService chatApplicationService;

    @MockBean
    private AuthenticatedUserGuard authenticatedUserGuard;

    @Test
    void streamChatEmitsContractEventFamily() throws Exception {
        ChatRequest request = new ChatRequest("u1", "s1", "1+1等于几", "data-structure", false, false, null);
        ChatResponse response = ChatResponse.completedDirect(
                request,
                "req-sse",
                "simple_fact",
                "direct",
                "2",
                Map.of("topic", "算术", "steps", List.of("1+1=2")),
                Map.of("didUseAnyTool", false)
        );
        when(authenticatedUserGuard.requireMatchingUser(eq("u1"), any(ChatRequest.class))).thenReturn("u1");
        when(chatApplicationService.newRequestId(nullable(String.class))).thenReturn("req-sse");
        when(chatApplicationService.chatSync(any(ChatRequest.class), eq("req-sse"), eq(SourcePolicy.OPEN_TOOLS)))
                .thenReturn(response);

        MvcResult result = mockMvc.perform(post("/api/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .header("X-Authenticated-User-ID", "u1")
                        .content("""
                                {
                                  "user_id": "u1",
                                  "session_id": "s1",
                                  "question": "1+1等于几",
                                  "subject_id": "data-structure",
                                  "thinking_mode": false,
                                  "allow_web": false
                                }
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                .andExpect(content().string(containsString("event:status")))
                .andExpect(content().string(containsString("event:routing")))
                .andExpect(content().string(containsString("event:retrieval")))
                .andExpect(content().string(containsString("event:answer_delta")))
                .andExpect(content().string(containsString("event:explanation")))
                .andExpect(content().string(containsString("event:quiz")))
                .andExpect(content().string(containsString("event:memory")))
                .andExpect(content().string(containsString("event:done")))
                .andExpect(content().string(containsString("\"final_answer\":\"2\"")))
                .andExpect(content().string(containsString("\"streaming_mode\":\"sync\"")))
                .andExpect(content().string(containsString("\"is_synthetic_delta\":true")))
                .andExpect(content().string(containsString("\"execution_mode\":\"direct_answer\"")))
                .andExpect(content().string(containsString("\"source_usage\":\"no_external_sources\"")))
                .andExpect(content().string(containsString("\"tool_invocation_trace\":{\"didUseAnyTool\":false}")));
    }

    @Test
    void streamChatUsesClientRequestHeaderWhenBodyOmitsIt() throws Exception {
        ChatRequest request = new ChatRequest("u1", "s1", "详细解释 Java DDD", "data-structure", false, false, "client-sse-header");
        ChatResponse response = ChatResponse.completedDirect(
                request,
                "req-sse-header",
                "concept",
                "explain",
                "DDD 把业务规则放在领域层。",
                Map.of("topic", "DDD"),
                Map.of()
        );
        when(authenticatedUserGuard.requireMatchingUser(eq("u1"), any(ChatRequest.class))).thenReturn("u1");
        when(chatApplicationService.newRequestId("req-sse-header")).thenReturn("req-sse-header");
        when(chatApplicationService.chatSync(any(ChatRequest.class), eq("req-sse-header"), eq(SourcePolicy.OPEN_TOOLS)))
                .thenReturn(response);

        MvcResult result = mockMvc.perform(post("/api/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .header("X-Authenticated-User-ID", "u1")
                        .header("X-Request-ID", "req-sse-header")
                        .header("X-Client-Request-ID", "client-sse-header")
                        .content("""
                                {
                                  "user_id": "u1",
                                  "session_id": "s1",
                                  "question": "详细解释 Java DDD",
                                  "subject_id": "data-structure",
                                  "thinking_mode": false,
                                  "allow_web": false
                                }
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                .andExpect(content().string(containsString("event:done")));

        ArgumentCaptor<ChatRequest> requestCaptor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(authenticatedUserGuard).requireMatchingUser(eq("u1"), requestCaptor.capture());
        assertThat(requestCaptor.getValue().clientRequestId()).isEqualTo("client-sse-header");
        verify(chatApplicationService).chatSync(requestCaptor.getValue(), "req-sse-header", SourcePolicy.OPEN_TOOLS);
    }

    @Test
    void streamChatRejectsUnknownSourcePolicyBeforeDispatch() throws Exception {
        when(authenticatedUserGuard.requireMatchingUser(eq("u1"), any(ChatRequest.class))).thenReturn("u1");
        when(chatApplicationService.newRequestId("req-sse-policy")).thenReturn("req-sse-policy");

        mockMvc.perform(post("/api/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .header("X-Authenticated-User-ID", "u1")
                        .header("X-Request-ID", "req-sse-policy")
                        .header("X-Source-Policy", "notebook-only")
                        .content("""
                                {
                                  "user_id": "u1",
                                  "session_id": "s1",
                                  "question": "今天 HTTP 最新版本是什么？",
                                  "subject_id": "data-structure",
                                  "thinking_mode": false,
                                  "allow_web": true
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("\"reason\":\"validation_error\"")))
                .andExpect(content().string(containsString("unsupported source_policy: notebook-only")));

        verify(chatApplicationService, never()).chatSync(any(), any(), any());
    }

    @Test
    void streamChatUsesDurableResponseSessionForIdempotentReplayEvents() throws Exception {
        ChatRequest originalRequest = new ChatRequest(
                "u1",
                "s-original",
                "详细解释 TCP 三次握手",
                "computer-network",
                false,
                false,
                "client-sse-replay"
        );
        ChatResponse response = ChatResponse.completedDirect(
                originalRequest,
                "req-original",
                "concept",
                "explain",
                "TCP 三次握手用于建立可靠连接。",
                Map.of("topic", "TCP"),
                Map.of()
        );
        when(authenticatedUserGuard.requireMatchingUser(eq("u1"), any(ChatRequest.class))).thenReturn("u1");
        when(chatApplicationService.newRequestId("req-retry")).thenReturn("req-retry");
        when(chatApplicationService.chatSync(any(ChatRequest.class), eq("req-retry"), eq(SourcePolicy.OPEN_TOOLS)))
                .thenReturn(response);

        MvcResult result = mockMvc.perform(post("/api/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .header("X-Authenticated-User-ID", "u1")
                        .header("X-Request-ID", "req-retry")
                        .header("X-Client-Request-ID", "client-sse-replay")
                        .content("""
                                {
                                  "user_id": "u1",
                                  "session_id": "s-retry",
                                  "question": "1+1等于几",
                                  "subject_id": "data-structure",
                                  "thinking_mode": false,
                                  "allow_web": false
                                }
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                .andExpect(content().string(containsString("\"session_id\":\"s-original\"")))
                .andExpect(content().string(not(containsString("\"session_id\":\"s-retry\""))))
                .andExpect(content().string(containsString("\"request_id\":\"req-original\"")));
    }

    @Test
    void streamChatEmitsErrorEventForInlineFailedResponse() throws Exception {
        ChatRequest request = new ChatRequest("u1", "s1", "今天 HTTP 最新版本是什么？", "data-structure", false, true, null);
        ChatResponse response = failedResponse(request);
        when(authenticatedUserGuard.requireMatchingUser(eq("u1"), any(ChatRequest.class))).thenReturn("u1");
        when(chatApplicationService.newRequestId(nullable(String.class))).thenReturn("req-failed");
        when(chatApplicationService.chatSync(any(ChatRequest.class), eq("req-failed"), eq(SourcePolicy.OPEN_TOOLS)))
                .thenReturn(response);

        MvcResult result = mockMvc.perform(post("/api/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .header("X-Authenticated-User-ID", "u1")
                        .content("""
                                {
                                  "user_id": "u1",
                                  "session_id": "s1",
                                  "question": "今天 HTTP 最新版本是什么？",
                                  "subject_id": "data-structure",
                                  "thinking_mode": false,
                                  "allow_web": true
                                }
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                .andExpect(content().string(containsString("event:status")))
                .andExpect(content().string(containsString("event:routing")))
                .andExpect(content().string(containsString("event:retrieval")))
                .andExpect(content().string(containsString("event:error")))
                .andExpect(content().string(containsString("\"reason\":\"workflow_error\"")))
                .andExpect(content().string(containsString("\"retryable\":true")))
                .andExpect(content().string(containsString("\"retry_after_ms\":75")))
                .andExpect(content().string(containsString("\"job_id\":\"job-failed\"")))
                .andExpect(content().string(not(containsString("event:done"))));
    }

    @Test
    void streamChatPendingExplanationIncludesPollingMetadata() throws Exception {
        ChatRequest request = new ChatRequest("u1", "s1", "详细解释 Java DDD", "data-structure", false, false, null);
        ChatResponse response = pendingResponse(request);
        when(authenticatedUserGuard.requireMatchingUser(eq("u1"), any(ChatRequest.class))).thenReturn("u1");
        when(chatApplicationService.newRequestId(nullable(String.class))).thenReturn("req-pending");
        when(chatApplicationService.chatSync(any(ChatRequest.class), eq("req-pending"), eq(SourcePolicy.OPEN_TOOLS)))
                .thenReturn(response);

        MvcResult result = mockMvc.perform(post("/api/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .header("X-Authenticated-User-ID", "u1")
                        .content("""
                                {
                                  "user_id": "u1",
                                  "session_id": "s1",
                                  "question": "详细解释 Java DDD",
                                  "subject_id": "data-structure",
                                  "thinking_mode": false,
                                  "allow_web": false
                                }
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                .andExpect(content().string(containsString("event:status")))
                .andExpect(content().string(containsString("\"stream_stage\":\"chat_async_job\"")))
                .andExpect(content().string(containsString("\"stage_label\"")))
                .andExpect(content().string(containsString("\"detail\"")))
                .andExpect(content().string(containsString("\"job_id\":\"job-pending\"")))
                .andExpect(content().string(containsString("\"request_id\":\"req-pending\"")))
                .andExpect(content().string(containsString("\"retry_after_ms\":75")))
                .andExpect(content().string(containsString("\"retryable\":true")))
                .andExpect(content().string(containsString("event:explanation")))
                .andExpect(content().string(containsString("\"status\":\"" + Contracts.ChatResponseStatuses.PENDING + "\"")))
                .andExpect(content().string(containsString("\"job_id\":\"job-pending\"")))
                .andExpect(content().string(containsString("\"request_id\":\"req-pending\"")))
                .andExpect(content().string(containsString("\"retry_after_ms\":75")))
                .andExpect(content().string(containsString("\"retryable\":true")))
                .andExpect(content().string(containsString("\"streaming_mode\":\"sync\"")))
                .andExpect(content().string(containsString("\"is_synthetic_delta\":true")))
                .andExpect(content().string(containsString("\"streaming_degraded_reason\":\"chat_async_job_pending\"")))
                .andExpect(content().string(containsString("event:done")));
    }

    private ChatResponse failedResponse(ChatRequest request) {
        return new ChatResponse(
                request.sessionId(),
                "realtime_or_fresh",
                "explain",
                "后台任务失败",
                Map.of("topic", "任务失败", "steps", List.of("请稍后重试。")),
                List.of(),
                null,
                null,
                MemoryPayload.empty(),
                Contracts.ChatResponseStatuses.FAILED,
                "job-failed",
                "req-failed",
                75,
                true,
                List.of(),
                List.of(),
                Map.of(),
                true,
                false,
                "workflow_error",
                List.of(),
                "async_ai_worker",
                null,
                "web",
                null,
                null,
                null,
                false,
                null,
                List.of(),
                null,
                "sync",
                0,
                "workflow_error",
                true
        );
    }

    private ChatResponse pendingResponse(ChatRequest request) {
        return new ChatResponse(
                request.sessionId(),
                "concept",
                "explain",
                "我正在整理答案，稍等一下就好。",
                Map.of("topic", "正在整理答案", "steps", List.of("客户端按 retry_after_ms 轮询。")),
                List.of(),
                null,
                null,
                MemoryPayload.empty(),
                Contracts.ChatResponseStatuses.PENDING,
                "job-pending",
                "req-pending",
                75,
                true,
                List.of(),
                List.of(),
                Map.of(),
                false,
                false,
                null,
                List.of(),
                "async_ai_worker",
                null,
                "notebook",
                null,
                null,
                null,
                false,
                null,
                List.of(),
                null,
                "sync",
                0,
                "chat_async_job_pending",
                false
        );
    }
}
