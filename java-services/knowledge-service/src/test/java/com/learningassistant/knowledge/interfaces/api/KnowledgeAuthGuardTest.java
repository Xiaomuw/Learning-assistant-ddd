package com.learningassistant.knowledge.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.learningassistant.knowledge.application.KnowledgeApplicationException;
import org.junit.jupiter.api.Test;

class KnowledgeAuthGuardTest {
    private final KnowledgeAuthGuard guard = new KnowledgeAuthGuard();

    @Test
    void requiresGatewayAuthenticatedUserHeader() {
        assertThatThrownBy(() -> guard.requireAuthenticatedUser(""))
                .isInstanceOf(KnowledgeApplicationException.class)
                .extracting("code")
                .isEqualTo("authentication_required");
    }

    @Test
    void normalizesAuthenticatedUserHeader() {
        assertThat(guard.requireAuthenticatedUser(" u1 ")).isEqualTo("u1");
    }
}
