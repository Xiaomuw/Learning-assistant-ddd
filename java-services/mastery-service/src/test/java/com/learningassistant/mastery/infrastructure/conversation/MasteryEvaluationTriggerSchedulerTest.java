package com.learningassistant.mastery.infrastructure.conversation;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.learningassistant.mastery.application.MasteryApplicationService;
import org.junit.jupiter.api.Test;

class MasteryEvaluationTriggerSchedulerTest {
    @Test
    void usesConfiguredBatchSizingWhenEnabled() {
        MasteryApplicationService service = mock(MasteryApplicationService.class);
        when(service.triggerPendingMasteryEvaluations("", "", 25, 7))
                .thenReturn(new MasteryApplicationService.MasteryEvaluationTriggerResult(
                        4,
                        2,
                        3,
                        0,
                        3
                ));
        MasteryEvaluationTriggerScheduler scheduler = new MasteryEvaluationTriggerScheduler(
                service,
                true,
                25,
                7
        );

        scheduler.triggerPendingMasteryEvaluations();

        verify(service).triggerPendingMasteryEvaluations("", "", 25, 7);
    }

    @Test
    void clampsInvalidConfiguredBatchSizingBeforeCallingApplicationService() {
        MasteryApplicationService service = mock(MasteryApplicationService.class);
        when(service.triggerPendingMasteryEvaluations("", "", 1, 1))
                .thenReturn(new MasteryApplicationService.MasteryEvaluationTriggerResult(
                        1,
                        1,
                        1,
                        0,
                        1
                ));
        MasteryEvaluationTriggerScheduler scheduler = new MasteryEvaluationTriggerScheduler(
                service,
                true,
                0,
                -3
        );

        scheduler.triggerPendingMasteryEvaluations();

        verify(service).triggerPendingMasteryEvaluations("", "", 1, 1);
    }

    @Test
    void doesNotCallApplicationServiceWhenDisabled() {
        MasteryApplicationService service = mock(MasteryApplicationService.class);
        MasteryEvaluationTriggerScheduler scheduler = new MasteryEvaluationTriggerScheduler(
                service,
                false,
                25,
                7
        );

        scheduler.triggerPendingMasteryEvaluations();

        verifyNoInteractions(service);
    }

    @Test
    void swallowsApplicationFailureSoSchedulerThreadSurvives() {
        MasteryApplicationService service = mock(MasteryApplicationService.class);
        doThrow(new IllegalStateException("conversation service unavailable"))
                .when(service)
                .triggerPendingMasteryEvaluations("", "", 25, 7);
        MasteryEvaluationTriggerScheduler scheduler = new MasteryEvaluationTriggerScheduler(
                service,
                true,
                25,
                7
        );

        assertThatCode(scheduler::triggerPendingMasteryEvaluations).doesNotThrowAnyException();

        verify(service).triggerPendingMasteryEvaluations("", "", 25, 7);
    }
}
