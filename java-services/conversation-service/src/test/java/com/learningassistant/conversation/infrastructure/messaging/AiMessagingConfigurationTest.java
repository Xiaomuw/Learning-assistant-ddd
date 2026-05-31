package com.learningassistant.conversation.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.learningassistant.contracts.generated.Contracts;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;

class AiMessagingConfigurationTest {
    private final AiMessagingConfiguration configuration = new AiMessagingConfiguration();

    @Test
    void bindsEveryResultQueueToGeneratedAsyncApiRoutingKey() {
        DirectExchange exchange = configuration.aiExchange("");
        DirectExchange deadLetterExchange = configuration.aiDeadLetterExchange("");
        Queue qaResult = configuration.qaResultQueue("conversation.qa.result", "");
        Queue practiceResult = configuration.practiceResultQueue("conversation.practice.result", "");
        Queue masteryResult = configuration.masteryResultQueue("conversation.mastery.result", "");
        Queue qaResultDlq = configuration.qaResultDeadLetterQueue("conversation.qa.result");
        Queue practiceResultDlq = configuration.practiceResultDeadLetterQueue("conversation.practice.result");
        Queue masteryResultDlq = configuration.masteryResultDeadLetterQueue("conversation.mastery.result");

        assertThat(exchange.getName()).isEqualTo(Contracts.aiTaskExchange(Contracts.AiTaskChannels.QA_REQUEST));
        assertThat(deadLetterExchange.getName()).isEqualTo(exchange.getName() + ".dlx");
        assertThat(qaResult.getArguments()).containsEntry("x-dead-letter-exchange", deadLetterExchange.getName());
        assertThat(practiceResult.getArguments()).containsEntry("x-dead-letter-exchange", deadLetterExchange.getName());
        assertThat(masteryResult.getArguments()).containsEntry("x-dead-letter-exchange", deadLetterExchange.getName());
        assertThat(configuration.qaResultBinding(qaResult, exchange).getRoutingKey())
                .isEqualTo(Contracts.AiTaskChannels.QA_RESULT.routingKey());
        assertThat(configuration.practiceResultBinding(practiceResult, exchange).getRoutingKey())
                .isEqualTo(Contracts.AiTaskChannels.PRACTICE_GENERATE_RESULT.routingKey());
        assertThat(configuration.masteryResultBinding(masteryResult, exchange).getRoutingKey())
                .isEqualTo(Contracts.AiTaskChannels.MASTERY_EVALUATE_RESULT.routingKey());
        assertThat(qaResultDlq.getName()).isEqualTo("conversation.qa.result.dlq");
        assertThat(practiceResultDlq.getName()).isEqualTo("conversation.practice.result.dlq");
        assertThat(masteryResultDlq.getName()).isEqualTo("conversation.mastery.result.dlq");
        assertThat(configuration.qaResultDeadLetterBinding(qaResultDlq, deadLetterExchange).getRoutingKey())
                .isEqualTo(Contracts.AiTaskChannels.QA_RESULT.routingKey());
        assertThat(configuration.practiceResultDeadLetterBinding(practiceResultDlq, deadLetterExchange).getRoutingKey())
                .isEqualTo(Contracts.AiTaskChannels.PRACTICE_GENERATE_RESULT.routingKey());
        assertThat(configuration.masteryResultDeadLetterBinding(masteryResultDlq, deadLetterExchange).getRoutingKey())
                .isEqualTo(Contracts.AiTaskChannels.MASTERY_EVALUATE_RESULT.routingKey());
    }

    @Test
    void declaresAndBindsEveryRequestQueueBeforeWorkerStarts() {
        DirectExchange exchange = configuration.aiExchange("");
        DirectExchange deadLetterExchange = configuration.aiDeadLetterExchange("");

        Queue qaRequest = configuration.qaRequestQueue("ai.qa.request", "");
        Queue practiceRequest = configuration.practiceRequestQueue("ai.practice.generate.request", "");
        Queue masteryRequest = configuration.masteryRequestQueue("ai.mastery.evaluate.request", "");
        Queue qaRequestDlq = configuration.qaRequestDeadLetterQueue("ai.qa.request");
        Queue practiceRequestDlq = configuration.practiceRequestDeadLetterQueue("ai.practice.generate.request");
        Queue masteryRequestDlq = configuration.masteryRequestDeadLetterQueue("ai.mastery.evaluate.request");

        assertThat(qaRequest.getName()).isEqualTo("ai.qa.request");
        assertThat(practiceRequest.getName()).isEqualTo("ai.practice.generate.request");
        assertThat(masteryRequest.getName()).isEqualTo("ai.mastery.evaluate.request");
        assertThat(deadLetterExchange.getName()).isEqualTo(exchange.getName() + ".dlx");
        assertThat(qaRequest.getArguments()).containsEntry("x-dead-letter-exchange", deadLetterExchange.getName());
        assertThat(practiceRequest.getArguments()).containsEntry("x-dead-letter-exchange", deadLetterExchange.getName());
        assertThat(masteryRequest.getArguments()).containsEntry("x-dead-letter-exchange", deadLetterExchange.getName());
        assertThat(configuration.qaRequestBinding(qaRequest, exchange).getRoutingKey())
                .isEqualTo(Contracts.AiTaskChannels.QA_REQUEST.routingKey());
        assertThat(configuration.practiceRequestBinding(practiceRequest, exchange).getRoutingKey())
                .isEqualTo(Contracts.AiTaskChannels.PRACTICE_GENERATE_REQUEST.routingKey());
        assertThat(configuration.masteryRequestBinding(masteryRequest, exchange).getRoutingKey())
                .isEqualTo(Contracts.AiTaskChannels.MASTERY_EVALUATE_REQUEST.routingKey());
        assertThat(qaRequestDlq.getName()).isEqualTo("ai.qa.request.dlq");
        assertThat(practiceRequestDlq.getName()).isEqualTo("ai.practice.generate.request.dlq");
        assertThat(masteryRequestDlq.getName()).isEqualTo("ai.mastery.evaluate.request.dlq");
        assertThat(configuration.qaRequestDeadLetterBinding(qaRequestDlq, deadLetterExchange).getRoutingKey())
                .isEqualTo(Contracts.AiTaskChannels.QA_REQUEST.routingKey());
        assertThat(configuration.practiceRequestDeadLetterBinding(practiceRequestDlq, deadLetterExchange).getRoutingKey())
                .isEqualTo(Contracts.AiTaskChannels.PRACTICE_GENERATE_REQUEST.routingKey());
        assertThat(configuration.masteryRequestDeadLetterBinding(masteryRequestDlq, deadLetterExchange).getRoutingKey())
                .isEqualTo(Contracts.AiTaskChannels.MASTERY_EVALUATE_REQUEST.routingKey());
    }
}
