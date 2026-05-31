package com.learningassistant.conversation.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.ai.SourcePolicy;
import com.learningassistant.contracts.chat.ChatJobResponse;
import com.learningassistant.contracts.chat.ChatRequest;
import com.learningassistant.contracts.chat.ChatResponse;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.conversation.application.ChatApplicationService;
import com.learningassistant.conversation.application.ChatApplicationService.DeleteSessionResult;
import com.learningassistant.conversation.application.ChatSessionView;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;

class ChatControllerContractTest {
    private final ChatApplicationService chatApplicationService = mock(ChatApplicationService.class);
    private final AuthenticatedUserGuard authenticatedUserGuard = mock(AuthenticatedUserGuard.class);
    private final ChatController controller = new ChatController(chatApplicationService, authenticatedUserGuard);
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void publicChatRoutesStayAlignedWithGeneratedOpenApiOperations() throws Exception {
        assertRoute(
                ChatController.class.getMethod(
                        "chat",
                        Contracts.ChatRequest.class,
                        String.class,
                        String.class,
                        String.class,
                        String.class
                ),
                Contracts.PublicApiOperations.STREAM_CHAT
        );
        assertThat(ChatController.class.getMethod(
                "chat",
                Contracts.ChatRequest.class,
                String.class,
                String.class,
                String.class,
                String.class
        ).getAnnotation(PostMapping.class).produces()).containsExactly(MediaType.TEXT_EVENT_STREAM_VALUE);
        assertRoute(
                ChatController.class.getMethod(
                        "chatSync",
                        Contracts.ChatRequest.class,
                        String.class,
                        String.class,
                        String.class,
                        String.class
                ),
                Contracts.PublicApiOperations.CHAT_SYNC
        );
        assertRoute(
                ChatController.class.getMethod("getChatJob", String.class, String.class),
                Contracts.PublicApiOperations.GET_CHAT_JOB
        );
        assertRoute(
                ChatController.class.getMethod("pollChatJob", String.class, String.class),
                Contracts.PublicApiOperations.POLL_CHAT_JOB
        );
        assertRoute(
                ChatController.class.getMethod("listSessions", String.class, String.class),
                Contracts.PublicApiOperations.LIST_SESSIONS
        );
        assertRoute(
                ChatController.class.getMethod("deleteSession", String.class, String.class, String.class),
                Contracts.PublicApiOperations.DELETE_SESSION
        );
    }

    @Test
    void chatSyncUsesGeneratedRequestAndResponseContract() throws Exception {
        Contracts.ChatRequest request = objectMapper.readValue("""
                {
                  "user_id": "u1",
                  "session_id": "s1",
                  "question": "1+1等于几",
                  "subject_id": "data-structure",
                  "thinking_mode": false,
                  "allow_web": false,
                  "client_request_id": "client-chat-1"
                }
                """, Contracts.ChatRequest.class);
        ChatRequest applicationRequest = new ChatRequest(
                "u1",
                "s1",
                "1+1等于几",
                "data-structure",
                false,
                false,
                "client-chat-1"
        );
        when(authenticatedUserGuard.requireMatchingUser(eq("u1"), any(ChatRequest.class))).thenReturn("u1");
        when(chatApplicationService.newRequestId("req-header")).thenReturn("req-header");
        when(chatApplicationService.chatSync(any(ChatRequest.class), eq("req-header"), eq(SourcePolicy.OPEN_TOOLS)))
                .thenReturn(ChatResponse.completedDirect(
                        applicationRequest,
                        "req-header",
                        "simple_fact",
                        "fast",
                        "2",
                        Map.of("topic", "算术"),
                        Map.of("didUseAnyTool", false)
                ));

        Contracts.ChatResponse response = controller.chatSync(request, "req-header", "client-header-ignored", null, "u1");
        Map<String, Object> payload = toMap(response);

        assertThat(payload).containsEntry("session_id", "s1");
        assertThat(payload).containsEntry("question_type", "simple_fact");
        assertThat(payload).containsEntry("final_answer", "2");
        assertThat(payload).containsEntry("request_id", "req-header");
        assertThat(payload).containsEntry("retryable", false);
        assertThat((Map<String, Object>) payload.get("memory")).containsKeys("weak_points", "error_count");

        ArgumentCaptor<ChatRequest> requestCaptor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(authenticatedUserGuard).requireMatchingUser(eq("u1"), requestCaptor.capture());
        assertThat(requestCaptor.getValue().userId()).isEqualTo("u1");
        assertThat(requestCaptor.getValue().clientRequestId()).isEqualTo("client-chat-1");
        verify(chatApplicationService).chatSync(requestCaptor.getValue(), "req-header", SourcePolicy.OPEN_TOOLS);
    }

    @Test
    void chatSyncUsesClientRequestHeaderWhenBodyOmitsIt() throws Exception {
        Contracts.ChatRequest request = objectMapper.readValue("""
                {
                  "user_id": "u1",
                  "session_id": "s1",
                  "question": "解释 Java DDD",
                  "subject_id": "data-structure",
                  "thinking_mode": false,
                  "allow_web": false
                }
                """, Contracts.ChatRequest.class);
        when(authenticatedUserGuard.requireMatchingUser(eq("u1"), any(ChatRequest.class))).thenReturn("u1");
        when(chatApplicationService.newRequestId("req-header")).thenReturn("req-header");
        when(chatApplicationService.chatSync(any(ChatRequest.class), eq("req-header"), eq(SourcePolicy.OPEN_TOOLS)))
                .thenReturn(ChatResponse.completedDirect(
                        new ChatRequest("u1", "s1", "解释 Java DDD", "data-structure", false, false, "client-header-1"),
                        "req-header",
                        "concept",
                        "fast",
                        "DDD 把业务规则放在领域层。",
                        Map.of("topic", "DDD"),
                        Map.of()
                ));

        controller.chatSync(request, "req-header", "client-header-1", null, "u1");

        ArgumentCaptor<ChatRequest> requestCaptor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(authenticatedUserGuard).requireMatchingUser(eq("u1"), requestCaptor.capture());
        assertThat(requestCaptor.getValue().clientRequestId()).isEqualTo("client-header-1");
        verify(chatApplicationService).chatSync(requestCaptor.getValue(), "req-header", SourcePolicy.OPEN_TOOLS);
    }

    @Test
    void sourcePolicyRejectsUnknownNonBlankWireValue() {
        assertThat(SourcePolicy.fromWireValue(null)).isEqualTo(SourcePolicy.OPEN_TOOLS);
        assertThat(SourcePolicy.fromWireValue(" ")).isEqualTo(SourcePolicy.OPEN_TOOLS);
        assertThat(SourcePolicy.fromWireValue(Contracts.SourcePolicies.NOTEBOOK_ONLY))
                .isEqualTo(SourcePolicy.NOTEBOOK_ONLY);
        assertThat(SourcePolicy.fromWireValue(" " + Contracts.SourcePolicies.OPEN_TOOLS + " "))
                .isEqualTo(SourcePolicy.OPEN_TOOLS);

        assertThatThrownBy(() -> SourcePolicy.fromWireValue("notebook-only"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unsupported source_policy");
    }

    @Test
    void chatSyncRejectsUnknownSourcePolicyBeforeDispatch() throws Exception {
        Contracts.ChatRequest request = objectMapper.readValue("""
                {
                  "user_id": "u1",
                  "session_id": "s1",
                  "question": "今天 HTTP 最新版本是什么？",
                  "subject_id": "data-structure",
                  "thinking_mode": false,
                  "allow_web": true,
                  "client_request_id": "client-chat-policy"
                }
                """, Contracts.ChatRequest.class);
        when(authenticatedUserGuard.requireMatchingUser(eq("u1"), any(ChatRequest.class))).thenReturn("u1");

        assertThatThrownBy(() -> controller.chatSync(request, "req-policy", null, "notebook-only", "u1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unsupported source_policy");
        verify(chatApplicationService, never()).chatSync(any(), any(), any());
    }

    @Test
    void jobPollingUsesGeneratedJobResponseContract() throws Exception {
        when(authenticatedUserGuard.requireAuthenticatedUser("u1")).thenReturn("u1");
        when(chatApplicationService.getJob("u1", "job-1"))
                .thenReturn(new ChatJobResponse(
                        Contracts.ChatJobResponseStatuses.PENDING,
                        "job-1",
                        "req-1",
                        null,
                        null,
                        true,
                        2000
                ));

        Contracts.ChatJobResponse response = controller.pollChatJob("job-1", "u1");
        Map<String, Object> payload = toMap(response);

        assertThat(payload).containsEntry("status", Contracts.ChatJobResponseStatuses.PENDING);
        assertThat(payload).containsEntry("job_id", "job-1");
        assertThat(payload).containsEntry("request_id", "req-1");
        assertThat(payload).containsEntry("retryable", true);
        assertThat(payload).containsEntry("retry_after_ms", 2000);
    }

    @Test
    void sessionsAndDeleteUseGeneratedContracts() throws Exception {
        when(authenticatedUserGuard.requireMatchingUserId("u1", "u1")).thenReturn("u1");
        when(chatApplicationService.listSessions("u1")).thenReturn(List.of(new ChatSessionView(
                "s1",
                "u1",
                "data-structure",
                "栈练习",
                List.of(Map.of("role", "user", "content", "栈是什么？")),
                List.of(Map.of("question_id", "q1")),
                Map.of(
                        "active_topic", "栈",
                        "current_goal", "理解栈的后进先出",
                        "last_question_type", "concept",
                        "last_updated_at", "2026-05-17T08:05:00Z",
                        "open_loops", List.of("补一道栈题"),
                        "resolved_points", List.of("LIFO"),
                        "summary_text", "复习栈的基本性质"
                ),
                Instant.parse("2026-05-17T08:00:00Z"),
                Instant.parse("2026-05-17T08:05:00Z")
        )));
        when(chatApplicationService.deleteSession("u1", "s1")).thenReturn(new DeleteSessionResult("已删除会话", 1L));

        List<Contracts.ChatSession> sessions = controller.listSessions("u1", "u1");
        Map<String, Object> firstSession = toMap(sessions.getFirst());
        Contracts.MessageResponse deleted = controller.deleteSession("u1", "s1", "u1");
        Map<String, Object> deletePayload = toMap(deleted);

        assertThat(firstSession).containsEntry("id", "s1");
        assertThat(firstSession).containsEntry("user_id", "u1");
        assertThat(firstSession).containsEntry("subject_id", "data-structure");
        assertThat(firstSession).containsEntry("created_at", "2026-05-17T08:00:00Z");
        assertThat(firstSession).containsEntry("updated_at", "2026-05-17T08:05:00Z");
        Map<String, Object> sessionMemory = mapValue(firstSession.get("session_memory"));
        assertThat(sessionMemory)
                .containsEntry("summary_text", "复习栈的基本性质")
                .containsEntry("active_topic", "栈")
                .containsEntry("current_goal", "理解栈的后进先出")
                .containsEntry("last_question_type", "concept")
                .containsEntry("last_updated_at", "2026-05-17T08:05:00Z");
        assertThat(sessionMemory.get("open_loops")).isEqualTo(List.of("补一道栈题"));
        assertThat(sessionMemory.get("resolved_points")).isEqualTo(List.of("LIFO"));
        assertThat(sessionMemory).doesNotContainKey("weak_points");
        assertThat(deletePayload).containsExactlyEntriesOf(Map.of("message", "已删除会话"));
    }

    @Test
    void generatedChatRequestKeepsRequiredFieldValidationAtBoundary() {
        Contracts.ChatRequest request = new Contracts.ChatRequest(
                false,
                "client-chat-1",
                " ",
                "s1",
                "data-structure",
                false,
                "u1"
        );

        assertThatThrownBy(() -> controller.chatSync(request, "req-header", null, null, "u1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("question");
        verify(authenticatedUserGuard, never()).requireMatchingUser(any(), any(ChatRequest.class));
        verify(chatApplicationService, never()).chatSync(any(), any(), any());
    }

    private Map<String, Object> toMap(Object value) throws Exception {
        return objectMapper.readValue(objectMapper.writeValueAsString(value), new TypeReference<>() {});
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> mapValue(Object value) {
        return (Map<String, Object>) value;
    }

    private void assertRoute(Method method, Contracts.ApiOperation operation) {
        assertThat(methodPath(method, operation.method())).containsExactly(operation.path());
    }

    private String[] methodPath(Method method, String httpMethod) {
        return switch (httpMethod) {
            case "DELETE" -> mappingPath(
                    method.getAnnotation(DeleteMapping.class).value(),
                    method.getAnnotation(DeleteMapping.class).path()
            );
            case "GET" -> mappingPath(
                    method.getAnnotation(GetMapping.class).value(),
                    method.getAnnotation(GetMapping.class).path()
            );
            case "POST" -> mappingPath(
                    method.getAnnotation(PostMapping.class).value(),
                    method.getAnnotation(PostMapping.class).path()
            );
            default -> throw new IllegalArgumentException("Unsupported HTTP method in contract: " + httpMethod);
        };
    }

    private String[] mappingPath(String[] value, String[] path) {
        return value.length == 0 ? path : value;
    }
}
