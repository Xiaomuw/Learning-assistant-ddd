package com.learningassistant.conversation.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.learningassistant.contracts.ai.AiTaskCommand;
import com.learningassistant.contracts.ai.AiTaskType;
import com.learningassistant.contracts.ai.SourcePolicy;
import com.learningassistant.contracts.generated.Contracts;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

class RabbitAiTaskPublisherContractTest {
    @Test
    void publishesGeneratedAsyncApiCommandToRabbitMq() {
        RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
        RabbitAiTaskPublisher publisher = new RabbitAiTaskPublisher(rabbitTemplate, "");

        publisher.publish(new AiTaskCommand(
                "task-1",
                "request-1",
                "client-1",
                "user-1",
                "session-1",
                "notebook-1",
                AiTaskType.QA,
                SourcePolicy.NOTEBOOK_PLUS_EXTERNAL,
                true,
                "解释 HTTP 缓存",
                "deepseek-v4-pro",
                Map.of("internal_evidence_count", 2),
                5000,
                Map.of("trace_id", "trace-1")
        ));

        ArgumentCaptor<Contracts.AiTaskCommand> payloadCaptor = ArgumentCaptor.forClass(Contracts.AiTaskCommand.class);
        verify(rabbitTemplate).convertAndSend(
                eq(Contracts.aiTaskExchange(Contracts.AiTaskChannels.QA_REQUEST)),
                eq(Contracts.AiTaskChannels.QA_REQUEST.routingKey()),
                payloadCaptor.capture()
        );
        Contracts.AiTaskCommand payload = payloadCaptor.getValue();

        assertThat(payload.taskId()).isEqualTo("task-1");
        assertThat(payload.requestId()).isEqualTo("request-1");
        assertThat(payload.clientRequestId()).isEqualTo("client-1");
        assertThat(payload.userId()).isEqualTo("user-1");
        assertThat(payload.sessionId()).isEqualTo("session-1");
        assertThat(payload.notebookId()).isEqualTo("notebook-1");
        assertThat(payload.taskType()).isEqualTo(Contracts.AiTaskTypes.QA);
        assertThat(payload.sourcePolicy()).isEqualTo(Contracts.SourcePolicies.NOTEBOOK_PLUS_EXTERNAL);
        assertThat(payload.allowWeb()).isTrue();
        assertThat(payload.question()).isEqualTo("解释 HTTP 缓存");
        assertThat(payload.chatModel()).isEqualTo("deepseek-v4-pro");
        assertThat(payload.deadlineMs()).isEqualTo(5000);
        assertThat(payload.payload()).containsEntry("internal_evidence_count", 2);
        assertThat(payload.traceContext()).containsEntry("trace_id", "trace-1");
    }

    @Test
    void publishesEveryAiTaskTypeToGeneratedRequestChannel() {
        RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
        RabbitAiTaskPublisher publisher = new RabbitAiTaskPublisher(rabbitTemplate, "");

        publisher.publish(command("task-qa", AiTaskType.QA));
        publisher.publish(command("task-practice", AiTaskType.PRACTICE_GENERATION));
        publisher.publish(command("task-mastery", AiTaskType.MASTERY_EVALUATION));

        String exchange = Contracts.aiTaskExchange(Contracts.AiTaskChannels.QA_REQUEST);
        verify(rabbitTemplate).convertAndSend(
                eq(exchange),
                eq(Contracts.AiTaskChannels.QA_REQUEST.routingKey()),
                any(Contracts.AiTaskCommand.class)
        );
        verify(rabbitTemplate).convertAndSend(
                eq(exchange),
                eq(Contracts.AiTaskChannels.PRACTICE_GENERATE_REQUEST.routingKey()),
                any(Contracts.AiTaskCommand.class)
        );
        verify(rabbitTemplate).convertAndSend(
                eq(exchange),
                eq(Contracts.AiTaskChannels.MASTERY_EVALUATE_REQUEST.routingKey()),
                any(Contracts.AiTaskCommand.class)
        );
    }

    @Test
    void explicitExchangeConfigurationStillOverridesAsyncApiDefault() {
        RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
        RabbitAiTaskPublisher publisher = new RabbitAiTaskPublisher(rabbitTemplate, "custom.ai");

        publisher.publish(new AiTaskCommand(
                "task-1",
                "request-1",
                "client-1",
                "user-1",
                "session-1",
                "notebook-1",
                AiTaskType.QA,
                SourcePolicy.NOTEBOOK_PLUS_EXTERNAL,
                true,
                "解释 HTTP 缓存",
                "deepseek-v4-pro",
                Map.of(),
                5000,
                Map.of()
        ));

        verify(rabbitTemplate).convertAndSend(
                eq("custom.ai"),
                eq(Contracts.AiTaskChannels.QA_REQUEST.routingKey()),
                org.mockito.ArgumentMatchers.any(Contracts.AiTaskCommand.class)
        );
    }

    private AiTaskCommand command(String taskId, AiTaskType taskType) {
        return new AiTaskCommand(
                taskId,
                "request-" + taskId,
                "client-" + taskId,
                "user-1",
                "session-1",
                "notebook-1",
                taskType,
                SourcePolicy.OPEN_TOOLS,
                false,
                "解释 HTTP 缓存",
                "deepseek-v4-pro",
                Map.of(),
                5000,
                Map.of()
        );
    }
}
