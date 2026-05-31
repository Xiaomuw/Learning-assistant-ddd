package com.learningassistant.mastery.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.AppendLearningEventsResponse;
import com.learningassistant.contracts.generated.Contracts.LearningEvent;
import com.learningassistant.contracts.generated.Contracts.LearningEventsRequest;
import com.learningassistant.contracts.generated.Contracts.MasteryEvaluationTriggerRequest;
import com.learningassistant.contracts.generated.Contracts.MasteryEvaluationTriggerResponse;
import com.learningassistant.mastery.application.MasteryApplicationService;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;

class InternalMasteryControllerTest {
    @Test
    void internalMasteryRoutesStayAlignedWithGeneratedOpenApiOperations() throws Exception {
        Method appendEvents = InternalMasteryController.class.getMethod("appendEvents", LearningEventsRequest.class);
        assertRoute(appendEvents, Contracts.InternalApiOperations.APPEND_LEARNING_EVENTS);
        assertResponseStatus(appendEvents, Contracts.InternalApiOperations.APPEND_LEARNING_EVENTS, HttpStatus.ACCEPTED);

        Method triggerPendingEvaluations = InternalMasteryController.class.getMethod(
                "triggerPendingEvaluations",
                MasteryEvaluationTriggerRequest.class
        );
        assertRoute(
                triggerPendingEvaluations,
                Contracts.InternalApiOperations.TRIGGER_PENDING_MASTERY_EVALUATIONS
        );
        assertThat(Contracts.InternalApiOperations.TRIGGER_PENDING_MASTERY_EVALUATIONS.successStatuses())
                .containsExactly(HttpStatus.OK.value());
    }

    @Test
    void appendEventsUsesGeneratedRequestAndResponseContract() {
        MasteryApplicationService service = mock(MasteryApplicationService.class);
        when(service.appendEvents(List.of(new MasteryApplicationService.LearningEventCommand(
                "event-1",
                "qa.exposure",
                "u1",
                "data-structure",
                "stack",
                "run-1",
                "hash-1",
                Map.of("knowledge_point", "栈")
        )))).thenReturn(new MasteryApplicationService.AppendEventsResult(1, 1, 0));
        InternalMasteryController controller = new InternalMasteryController(service, 50, 50);

        AppendLearningEventsResponse response = controller.appendEvents(new LearningEventsRequest(List.of(
                new LearningEvent(
                        "stack",
                        "qa.exposure",
                        "run-1",
                        "hash-1",
                        "event-1",
                        Map.of("knowledge_point", "栈"),
                        "data-structure",
                        "u1"
                )
        )));

        assertThat(response.accepted()).isEqualTo(1);
        assertThat(response.inserted()).isEqualTo(1);
        assertThat(response.duplicates()).isZero();
        verify(service).appendEvents(List.of(new MasteryApplicationService.LearningEventCommand(
                "event-1",
                "qa.exposure",
                "u1",
                "data-structure",
                "stack",
                "run-1",
                "hash-1",
                Map.of("knowledge_point", "栈")
        )));
    }

    @Test
    void triggerPendingEvaluationsUsesGeneratedRequestAndResponseContract() {
        MasteryApplicationService service = mock(MasteryApplicationService.class);
        when(service.triggerPendingMasteryEvaluations("u1", "data-structure", 25, 7))
                .thenReturn(new MasteryApplicationService.MasteryEvaluationTriggerResult(
                        4,
                        2,
                        3,
                        1,
                        3
                ));
        InternalMasteryController controller = new InternalMasteryController(service, 50, 50);

        MasteryEvaluationTriggerResponse response = controller.triggerPendingEvaluations(
                new MasteryEvaluationTriggerRequest(25, 7, "data-structure", "u1")
        );

        assertThat(response.scannedEvents()).isEqualTo(4);
        assertThat(response.triggeredBatches()).isEqualTo(2);
        assertThat(response.triggeredEvents()).isEqualTo(3);
        assertThat(response.failedBatches()).isEqualTo(1);
        assertThat(response.consumedEvents()).isEqualTo(3);
        verify(service).triggerPendingMasteryEvaluations("u1", "data-structure", 25, 7);
    }

    @Test
    void triggerPendingEvaluationsDefaultsEmptyRequestToConfiguredBatchSizing() {
        MasteryApplicationService service = mock(MasteryApplicationService.class);
        when(service.triggerPendingMasteryEvaluations("", "", 25, 7))
                .thenReturn(new MasteryApplicationService.MasteryEvaluationTriggerResult(
                        1,
                        1,
                        1,
                        0,
                        1
                ));
        InternalMasteryController controller = new InternalMasteryController(service, 25, 7);

        MasteryEvaluationTriggerResponse response = controller.triggerPendingEvaluations(null);

        assertThat(response.scannedEvents()).isEqualTo(1);
        assertThat(response.triggeredBatches()).isEqualTo(1);
        assertThat(response.triggeredEvents()).isEqualTo(1);
        assertThat(response.failedBatches()).isZero();
        assertThat(response.consumedEvents()).isEqualTo(1);
        verify(service).triggerPendingMasteryEvaluations("", "", 25, 7);
    }

    @Test
    void triggerPendingEvaluationsClampsInvalidConfiguredBatchSizing() {
        MasteryApplicationService service = mock(MasteryApplicationService.class);
        when(service.triggerPendingMasteryEvaluations("", "", 1, 1))
                .thenReturn(new MasteryApplicationService.MasteryEvaluationTriggerResult(
                        1,
                        1,
                        1,
                        0,
                        1
                ));
        InternalMasteryController controller = new InternalMasteryController(service, 0, -3);

        MasteryEvaluationTriggerResponse response = controller.triggerPendingEvaluations(null);

        assertThat(response.triggeredBatches()).isEqualTo(1);
        verify(service).triggerPendingMasteryEvaluations("", "", 1, 1);
    }

    private void assertRoute(Method method, Contracts.ApiOperation operation) {
        assertThat(prefixedMethodPath(method, operation.method())).containsExactly(operation.path());
        assertThat(operation.pathParameters()).isEmpty();
        assertThat(operation.queryParameters()).isEmpty();
    }

    private String[] prefixedMethodPath(Method method, String httpMethod) {
        String prefix = mappingPath(
                InternalMasteryController.class.getAnnotation(RequestMapping.class).value(),
                InternalMasteryController.class.getAnnotation(RequestMapping.class).path()
        )[0];
        return Arrays.stream(methodPath(method, httpMethod))
                .map(path -> prefix + path)
                .toArray(String[]::new);
    }

    private String[] methodPath(Method method, String httpMethod) {
        return switch (httpMethod) {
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

    private void assertResponseStatus(Method method, Contracts.ApiOperation operation, HttpStatus expectedStatus) {
        ResponseStatus responseStatus = method.getAnnotation(ResponseStatus.class);
        assertThat(responseStatus).isNotNull();
        HttpStatus effectiveStatus = responseStatus.code() == HttpStatus.INTERNAL_SERVER_ERROR
                ? responseStatus.value()
                : responseStatus.code();
        assertThat(effectiveStatus).isEqualTo(expectedStatus);
        assertThat(operation.successStatuses()).containsExactly(expectedStatus.value());
    }
}
