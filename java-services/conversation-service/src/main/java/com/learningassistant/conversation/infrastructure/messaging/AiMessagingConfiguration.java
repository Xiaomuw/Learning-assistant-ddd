package com.learningassistant.conversation.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AiMessagingConfiguration {
    @Bean
    DirectExchange aiExchange(@Value("${learning.ai.exchange:}") String exchange) {
        return new DirectExchange(AiMessagingContractDefaults.exchangeOrDefault(exchange), true, false);
    }

    @Bean
    DirectExchange aiDeadLetterExchange(@Value("${learning.ai.exchange:}") String exchange) {
        return new DirectExchange(AiMessagingContractDefaults.exchangeOrDefault(exchange) + ".dlx", true, false);
    }

    @Bean
    Queue qaRequestQueue(@Value("${learning.ai.queue.qa-request}") String queueName, @Value("${learning.ai.exchange:}") String exchange) {
        return durableQueue(queueName, AiMessagingContractDefaults.exchangeOrDefault(exchange));
    }

    @Bean
    Queue qaResultQueue(@Value("${learning.ai.queue.qa-result}") String queueName, @Value("${learning.ai.exchange:}") String exchange) {
        return durableQueue(queueName, AiMessagingContractDefaults.exchangeOrDefault(exchange));
    }

    @Bean
    Queue practiceRequestQueue(@Value("${learning.ai.queue.practice-generate-request}") String queueName, @Value("${learning.ai.exchange:}") String exchange) {
        return durableQueue(queueName, AiMessagingContractDefaults.exchangeOrDefault(exchange));
    }

    @Bean
    Queue practiceResultQueue(@Value("${learning.ai.queue.practice-result}") String queueName, @Value("${learning.ai.exchange:}") String exchange) {
        return durableQueue(queueName, AiMessagingContractDefaults.exchangeOrDefault(exchange));
    }

    @Bean
    Queue masteryRequestQueue(@Value("${learning.ai.queue.mastery-evaluate-request}") String queueName, @Value("${learning.ai.exchange:}") String exchange) {
        return durableQueue(queueName, AiMessagingContractDefaults.exchangeOrDefault(exchange));
    }

    @Bean
    Queue masteryResultQueue(@Value("${learning.ai.queue.mastery-result}") String queueName, @Value("${learning.ai.exchange:}") String exchange) {
        return durableQueue(queueName, AiMessagingContractDefaults.exchangeOrDefault(exchange));
    }

    @Bean
    Queue qaRequestDeadLetterQueue(@Value("${learning.ai.queue.qa-request}") String queueName) {
        return deadLetterQueue(queueName);
    }

    @Bean
    Queue practiceRequestDeadLetterQueue(@Value("${learning.ai.queue.practice-generate-request}") String queueName) {
        return deadLetterQueue(queueName);
    }

    @Bean
    Queue masteryRequestDeadLetterQueue(@Value("${learning.ai.queue.mastery-evaluate-request}") String queueName) {
        return deadLetterQueue(queueName);
    }

    @Bean
    Queue qaResultDeadLetterQueue(@Value("${learning.ai.queue.qa-result}") String queueName) {
        return deadLetterQueue(queueName);
    }

    @Bean
    Queue practiceResultDeadLetterQueue(@Value("${learning.ai.queue.practice-result}") String queueName) {
        return deadLetterQueue(queueName);
    }

    @Bean
    Queue masteryResultDeadLetterQueue(@Value("${learning.ai.queue.mastery-result}") String queueName) {
        return deadLetterQueue(queueName);
    }

    @Bean
    Binding qaRequestBinding(Queue qaRequestQueue, DirectExchange aiExchange) {
        return BindingBuilder.bind(qaRequestQueue).to(aiExchange).with(Contracts.AiTaskChannels.QA_REQUEST.routingKey());
    }

    @Bean
    Binding qaResultBinding(Queue qaResultQueue, DirectExchange aiExchange) {
        return BindingBuilder.bind(qaResultQueue).to(aiExchange).with(Contracts.AiTaskChannels.QA_RESULT.routingKey());
    }

    @Bean
    Binding practiceRequestBinding(Queue practiceRequestQueue, DirectExchange aiExchange) {
        return BindingBuilder.bind(practiceRequestQueue).to(aiExchange).with(Contracts.AiTaskChannels.PRACTICE_GENERATE_REQUEST.routingKey());
    }

    @Bean
    Binding practiceResultBinding(Queue practiceResultQueue, DirectExchange aiExchange) {
        return BindingBuilder.bind(practiceResultQueue).to(aiExchange).with(Contracts.AiTaskChannels.PRACTICE_GENERATE_RESULT.routingKey());
    }

    @Bean
    Binding masteryRequestBinding(Queue masteryRequestQueue, DirectExchange aiExchange) {
        return BindingBuilder.bind(masteryRequestQueue).to(aiExchange).with(Contracts.AiTaskChannels.MASTERY_EVALUATE_REQUEST.routingKey());
    }

    @Bean
    Binding masteryResultBinding(Queue masteryResultQueue, DirectExchange aiExchange) {
        return BindingBuilder.bind(masteryResultQueue).to(aiExchange).with(Contracts.AiTaskChannels.MASTERY_EVALUATE_RESULT.routingKey());
    }

    @Bean
    Binding qaRequestDeadLetterBinding(Queue qaRequestDeadLetterQueue, DirectExchange aiDeadLetterExchange) {
        return BindingBuilder.bind(qaRequestDeadLetterQueue).to(aiDeadLetterExchange).with(Contracts.AiTaskChannels.QA_REQUEST.routingKey());
    }

    @Bean
    Binding practiceRequestDeadLetterBinding(Queue practiceRequestDeadLetterQueue, DirectExchange aiDeadLetterExchange) {
        return BindingBuilder.bind(practiceRequestDeadLetterQueue).to(aiDeadLetterExchange).with(Contracts.AiTaskChannels.PRACTICE_GENERATE_REQUEST.routingKey());
    }

    @Bean
    Binding masteryRequestDeadLetterBinding(Queue masteryRequestDeadLetterQueue, DirectExchange aiDeadLetterExchange) {
        return BindingBuilder.bind(masteryRequestDeadLetterQueue).to(aiDeadLetterExchange).with(Contracts.AiTaskChannels.MASTERY_EVALUATE_REQUEST.routingKey());
    }

    @Bean
    Binding qaResultDeadLetterBinding(Queue qaResultDeadLetterQueue, DirectExchange aiDeadLetterExchange) {
        return BindingBuilder.bind(qaResultDeadLetterQueue).to(aiDeadLetterExchange).with(Contracts.AiTaskChannels.QA_RESULT.routingKey());
    }

    @Bean
    Binding practiceResultDeadLetterBinding(Queue practiceResultDeadLetterQueue, DirectExchange aiDeadLetterExchange) {
        return BindingBuilder.bind(practiceResultDeadLetterQueue).to(aiDeadLetterExchange).with(Contracts.AiTaskChannels.PRACTICE_GENERATE_RESULT.routingKey());
    }

    @Bean
    Binding masteryResultDeadLetterBinding(Queue masteryResultDeadLetterQueue, DirectExchange aiDeadLetterExchange) {
        return BindingBuilder.bind(masteryResultDeadLetterQueue).to(aiDeadLetterExchange).with(Contracts.AiTaskChannels.MASTERY_EVALUATE_RESULT.routingKey());
    }

    @Bean
    MessageConverter jacksonMessageConverter(ObjectMapper objectMapper) {
        return new Jackson2JsonMessageConverter(objectMapper);
    }

    @Bean
    SimpleRabbitListenerContainerFactory rabbitListenerContainerFactory(
            ConnectionFactory connectionFactory,
            MessageConverter messageConverter
    ) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        factory.setConnectionFactory(connectionFactory);
        factory.setMessageConverter(messageConverter);
        factory.setDefaultRequeueRejected(false);
        return factory;
    }

    private Queue durableQueue(String queueName, String exchange) {
        return QueueBuilder.durable(queueName)
                .withArgument("x-dead-letter-exchange", exchange + ".dlx")
                .build();
    }

    private Queue deadLetterQueue(String queueName) {
        return QueueBuilder.durable(queueName + ".dlq").build();
    }
}
