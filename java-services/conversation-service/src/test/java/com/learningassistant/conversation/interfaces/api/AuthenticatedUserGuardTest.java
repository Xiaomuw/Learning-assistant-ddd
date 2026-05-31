package com.learningassistant.conversation.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.learningassistant.contracts.chat.ChatRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class AuthenticatedUserGuardTest {
    private final AuthenticatedUserGuard guard = new AuthenticatedUserGuard();

    @Test
    void requiresAuthenticatedUserHeader() {
        assertThatThrownBy(() -> guard.requireAuthenticatedUser(""))
                .isInstanceOf(ChatAccessDeniedException.class)
                .extracting("status")
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void rejectsMismatchedChatRequestUser() {
        ChatRequest request = new ChatRequest("u1", "s1", "解释 TCP", "computer-network", false, false, null);

        assertThatThrownBy(() -> guard.requireMatchingUser("u2", request))
                .isInstanceOf(ChatAccessDeniedException.class)
                .extracting("status")
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void acceptsMatchingChatRequestUser() {
        ChatRequest request = new ChatRequest("u1", "s1", "解释 TCP", "computer-network", false, false, null);

        assertThat(guard.requireMatchingUser(" u1 ", request)).isEqualTo("u1");
    }

    @Test
    void acceptsMatchingPathUser() {
        assertThat(guard.requireMatchingUserId(" u1 ", "u1")).isEqualTo("u1");
    }
}
