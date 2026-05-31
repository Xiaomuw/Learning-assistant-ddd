package com.learningassistant.mastery.infrastructure.conversation;

import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ConversationMasteryEvaluationConfig {
    @Bean
    HttpClient masteryConversationHttpClient(@Value("${mastery.evaluation-trigger.timeout-ms:1500}") long timeoutMs) {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.max(250, timeoutMs)))
                .build();
    }
}
