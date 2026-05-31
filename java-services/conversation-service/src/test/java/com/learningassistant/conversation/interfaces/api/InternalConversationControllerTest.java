package com.learningassistant.conversation.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.chat.ChatJobResponse;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.ConversationTraceResponse;
import com.learningassistant.contracts.generated.Contracts.InternalAiJobResponse;
import com.learningassistant.contracts.generated.Contracts.MasteryEvaluationRequest;
import com.learningassistant.conversation.application.ChatApplicationService;
import com.learningassistant.conversation.application.MasteryEvaluationCommand;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

class InternalConversationControllerTest {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void internalConversationRoutesStayAlignedWithGeneratedOpenApiOperations() throws Exception {
        assertRoute(
                InternalConversationController.class.getMethod("getConversationTrace", String.class, String.class),
                Contracts.InternalApiOperations.GET_CONVERSATION_TRACE
        );
        assertRoute(
                InternalConversationController.class.getMethod(
                        "startMasteryEvaluation",
                        MasteryEvaluationRequest.class,
                        String.class
                ),
                Contracts.InternalApiOperations.START_MASTERY_EVALUATION
        );
    }

    @Test
    void returnsConversationTraceUsingGeneratedInternalContract() throws Exception {
        ChatApplicationService service = mock(ChatApplicationService.class);
        when(service.getLatestTrace("user-1", "session-1")).thenReturn(Map.of(
                "user_id", "user-1",
                "session_id", "session-1",
                "has_trace", true,
                "tool_invocation_trace", Map.of("toolCallCount", 2, "didUseWebSearch", false)
        ));

        InternalConversationController controller = new InternalConversationController(service, new ObjectMapper());

        ConversationTraceResponse response = controller.getConversationTrace("session-1", "user-1");

        assertThat(response.userId()).isEqualTo("user-1");
        assertThat(response.sessionId()).isEqualTo("session-1");
        assertThat(response.hasTrace()).isTrue();
        assertThat(response.toolInvocationTrace())
                .containsEntry("toolCallCount", 2)
                .containsEntry("didUseWebSearch", false);
        assertThat(toMap(response))
                .containsEntry("user_id", "user-1")
                .containsEntry("session_id", "session-1")
                .containsEntry("has_trace", true)
                .containsKey("tool_invocation_trace")
                .doesNotContainKeys("userId", "sessionId", "hasTrace", "toolInvocationTrace");
    }

    @Test
    void startsMasteryEvaluationUsingGeneratedInternalContract() {
        ChatApplicationService service = mock(ChatApplicationService.class);
        when(service.newRequestId("req-header")).thenReturn("req-header");
        when(service.startMasteryEvaluation(any(MasteryEvaluationCommand.class), eq("req-header")))
                .thenReturn(new ChatJobResponse(
                        Contracts.InternalAiJobResponseStatuses.PENDING,
                        "mastery-job-1",
                        "req-header",
                        null,
                        null,
                        true,
                        75
                ));

        InternalConversationController controller = new InternalConversationController(service, new ObjectMapper());

        InternalAiJobResponse response = controller.startMasteryEvaluation(new MasteryEvaluationRequest(
                "client-1",
                null,
                Map.of("learning_events", List.of(Map.of("id", "event-1"))),
                "评估 HTTP 掌握度",
                "session-1",
                "data-structure",
                "user-1"
        ), "req-header");

        assertThat(response.status()).isEqualTo(Contracts.InternalAiJobResponseStatuses.PENDING);
        assertThat(response.jobId()).isEqualTo("mastery-job-1");
        assertThat(response.requestId()).isEqualTo("req-header");
        assertThat(response.retryable()).isTrue();
        assertThat(response.retryAfterMs()).isEqualTo(75);

        ArgumentCaptor<MasteryEvaluationCommand> commandCaptor = ArgumentCaptor.forClass(MasteryEvaluationCommand.class);
        verify(service).startMasteryEvaluation(commandCaptor.capture(), eq("req-header"));
        MasteryEvaluationCommand command = commandCaptor.getValue();
        assertThat(command.userId()).isEqualTo("user-1");
        assertThat(command.sessionId()).isEqualTo("session-1");
        assertThat(command.notebookId()).isEqualTo("data-structure");
        assertThat(command.question()).isEqualTo("评估 HTTP 掌握度");
        assertThat(command.clientRequestId()).isEqualTo("client-1");
        assertThat(command.payload()).containsKey("learning_events");
    }

    @Test
    void rejectsMissingUserIdBeforeEnqueuingMasteryEvaluation() {
        ChatApplicationService service = mock(ChatApplicationService.class);
        when(service.newRequestId("req-header")).thenReturn("req-header");
        InternalConversationController controller = new InternalConversationController(service, new ObjectMapper());

        assertThatThrownBy(() -> controller.startMasteryEvaluation(new MasteryEvaluationRequest(
                "client-1",
                null,
                Map.of(),
                "评估 HTTP 掌握度",
                "session-1",
                "data-structure",
                " "
        ), "req-header"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("user_id");
    }

    private void assertRoute(Method method, Contracts.ApiOperation operation) {
        assertThat(prefixedMethodPath(method, operation.method())).containsExactly(operation.path());
        assertPathVariableNames(method, operation);
        assertRequestParamNames(method, operation);
        assertThat(operation.successStatuses()).containsExactly(200);
    }

    private String[] prefixedMethodPath(Method method, String httpMethod) {
        String prefix = mappingPath(
                InternalConversationController.class.getAnnotation(RequestMapping.class).value(),
                InternalConversationController.class.getAnnotation(RequestMapping.class).path()
        )[0];
        return Arrays.stream(methodPath(method, httpMethod))
                .map(path -> prefix + path)
                .toArray(String[]::new);
    }

    private String[] methodPath(Method method, String httpMethod) {
        return switch (httpMethod) {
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

    private void assertPathVariableNames(Method method, Contracts.ApiOperation operation) {
        List<String> pathVariableNames = Arrays.stream(method.getParameters())
                .flatMap(parameter -> Arrays.stream(parameter.getAnnotationsByType(PathVariable.class)))
                .map(this::pathVariableName)
                .toList();

        assertThat(pathVariableNames).containsExactlyElementsOf(operation.pathParameters());
    }

    private String pathVariableName(PathVariable annotation) {
        return annotation.name().isBlank() ? annotation.value() : annotation.name();
    }

    private void assertRequestParamNames(Method method, Contracts.ApiOperation operation) {
        List<String> requestParamNames = Arrays.stream(method.getParameters())
                .flatMap(parameter -> Arrays.stream(parameter.getAnnotationsByType(RequestParam.class)))
                .map(this::requestParamName)
                .toList();

        assertThat(requestParamNames).containsExactlyInAnyOrderElementsOf(operation.queryParameters());
    }

    private String requestParamName(RequestParam annotation) {
        return annotation.name().isBlank() ? annotation.value() : annotation.name();
    }

    private Map<String, Object> toMap(Object value) throws Exception {
        return objectMapper.readValue(objectMapper.writeValueAsString(value), new TypeReference<>() {});
    }
}
