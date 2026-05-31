package com.learningassistant.conversation.infrastructure.messaging;

import com.learningassistant.contracts.ai.AiTaskCommand;
import com.learningassistant.contracts.ai.AiTaskType;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.conversation.application.AiTaskPublisher;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class RabbitAiTaskPublisher implements AiTaskPublisher {
    private final RabbitTemplate rabbitTemplate;
    private final String exchange;

    public RabbitAiTaskPublisher(RabbitTemplate rabbitTemplate, @Value("${learning.ai.exchange:}") String exchange) {
        this.rabbitTemplate = rabbitTemplate;
        this.exchange = AiMessagingContractDefaults.exchangeOrDefault(exchange);
    }

    @Override
    public void publish(AiTaskCommand command) {
        rabbitTemplate.convertAndSend(exchange, routingKey(command.taskType()), toContract(command));
    }

    private Contracts.AiTaskCommand toContract(AiTaskCommand command) {
        return new Contracts.AiTaskCommand(
                command.allowWeb(),
                command.chatModel(),
                command.clientRequestId(),
                Math.toIntExact(command.deadlineMs()),
                command.notebookId(),
                command.payload(),
                command.question(),
                command.requestId(),
                command.sessionId(),
                command.sourcePolicy().wireValue(),
                command.taskId(),
                command.taskType().wireValue(),
                command.traceContext(),
                command.userId()
        );
    }

    private String routingKey(AiTaskType taskType) {
        return switch (taskType) {
            case QA -> Contracts.AiTaskChannels.QA_REQUEST.routingKey();
            case PRACTICE_GENERATION -> Contracts.AiTaskChannels.PRACTICE_GENERATE_REQUEST.routingKey();
            case MASTERY_EVALUATION -> Contracts.AiTaskChannels.MASTERY_EVALUATE_REQUEST.routingKey();
        };
    }
}
