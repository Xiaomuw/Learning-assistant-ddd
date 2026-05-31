package com.learningassistant.knowledge.application;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "knowledge.retrieval")
public record KnowledgeRetrievalProperties(boolean localTextFallbackEnabled) {
}
