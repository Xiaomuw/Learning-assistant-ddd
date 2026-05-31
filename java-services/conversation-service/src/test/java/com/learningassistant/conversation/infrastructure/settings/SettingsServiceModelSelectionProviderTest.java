package com.learningassistant.conversation.infrastructure.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.conversation.application.ModelSelection;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class SettingsServiceModelSelectionProviderTest {
    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void generatedJavaPublicApiRequestAddsApiPrefixAndRejectsInternalOperations() {
        Contracts.ApiRequest request = Contracts.buildPublicApiRequest(
                Contracts.PublicApiOperations.MODEL_HEALTH,
                Map.of(),
                Map.of("chat_model", "deepseek v4")
        );

        assertThat(request.operationId()).isEqualTo("modelHealth");
        assertThat(request.method()).isEqualTo("GET");
        assertThat(request.path()).isEqualTo("/api/settings/model/health?chat_model=deepseek%20v4");
        assertThat(request.successStatuses()).containsExactly(200);
        assertThat(Contracts.isExpectedSuccessStatus(request, 200)).isTrue();
        assertThat(Contracts.isExpectedSuccessStatus(request, 201)).isFalse();

        assertThatThrownBy(() -> Contracts.buildPublicApiRequest(Contracts.InternalApiOperations.GET_AI_WORKER_HEALTH))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("operation is not a public API operation");
    }

    @Test
    void parsesGeneratedModelConfigContractAndForwardsAuthenticatedUser() throws IOException {
        AtomicReference<String> authenticatedUser = new AtomicReference<>("");
        AtomicReference<String> requestMethod = new AtomicReference<>("");
        Contracts.ApiRequest apiRequest = Contracts.buildPublicApiRequest(Contracts.PublicApiOperations.GET_MODEL_SETTINGS);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(apiRequest.path(), exchange -> {
            requestMethod.set(exchange.getRequestMethod());
            authenticatedUser.set(exchange.getRequestHeaders().getFirst("X-Authenticated-User-ID"));
            byte[] body = """
                    {
                      "current_model": "deepseek-v4-flash",
                      "embedding_model": "gemini-embedding-2",
                      "available_models": [
                        {"id": "deepseek-v4-flash", "label": "DeepSeek Flash", "provider": "deepseek", "family": "chat"}
                      ],
                      "model_switching_enabled": true,
                      "model_switching_status": "%s",
                      "locked_model": "deepseek-v4-pro"
                    }
                    """.formatted(Contracts.ModelSwitchingStatuses.AVAILABLE).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        var provider = new SettingsServiceModelSelectionProvider(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                800,
                "deepseek-v4-pro",
                new ObjectMapper()
        );

        ModelSelection selection = provider.selectForUser(" u1 ");

        assertThat(selection.chatModel()).isEqualTo("deepseek-v4-flash");
        assertThat(selection.source()).isEqualTo("settings-service");
        assertThat(selection.metadata())
                .containsEntry("model_switching_enabled", true)
                .containsEntry("model_switching_status", Contracts.ModelSwitchingStatuses.AVAILABLE)
                .containsEntry("locked_model", "deepseek-v4-pro");
        assertThat(requestMethod).hasValue(apiRequest.method());
        assertThat(authenticatedUser).hasValue("u1");
    }

    @Test
    void fallsBackWhenSettingsResponseDoesNotMatchContract() throws IOException {
        Contracts.ApiRequest apiRequest = Contracts.buildPublicApiRequest(Contracts.PublicApiOperations.GET_MODEL_SETTINGS);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(apiRequest.path(), exchange -> {
            byte[] body = "{\"embedding_model\":\"gemini-embedding-2\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        var provider = new SettingsServiceModelSelectionProvider(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                800,
                "deepseek-v4-pro",
                new ObjectMapper()
        );

        ModelSelection selection = provider.selectForUser("u1");

        assertThat(selection.chatModel()).isEqualTo("deepseek-v4-pro");
        assertThat(selection.source()).isEqualTo("conversation-fallback");
        assertThat(selection.metadata()).containsEntry("reason", "settings_missing_current_model");
    }

    @Test
    void fallsBackWhenSettingsResponseUsesNonContractSuccessStatus() throws IOException {
        Contracts.ApiRequest apiRequest = Contracts.buildPublicApiRequest(Contracts.PublicApiOperations.GET_MODEL_SETTINGS);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(apiRequest.path(), exchange -> {
            byte[] body = """
                    {
                      "current_model": "deepseek-v4-flash",
                      "embedding_model": "gemini-embedding-2",
                      "available_models": [
                        {"id": "deepseek-v4-flash", "label": "DeepSeek Flash", "provider": "deepseek", "family": "chat"}
                      ],
                      "model_switching_enabled": true,
                      "model_switching_status": "%s",
                      "locked_model": "deepseek-v4-pro"
                    }
                    """.formatted(Contracts.ModelSwitchingStatuses.AVAILABLE).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(201, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        var provider = new SettingsServiceModelSelectionProvider(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                800,
                "deepseek-v4-pro",
                new ObjectMapper()
        );

        ModelSelection selection = provider.selectForUser("u1");

        assertThat(selection.chatModel()).isEqualTo("deepseek-v4-pro");
        assertThat(selection.source()).isEqualTo("conversation-fallback");
        assertThat(selection.metadata()).containsEntry("reason", "settings_status_201");
    }

    @Test
    void fallsBackWhenSettingsResponseUsesNonContractModelSwitchingStatus() throws IOException {
        Contracts.ApiRequest apiRequest = Contracts.buildPublicApiRequest(Contracts.PublicApiOperations.GET_MODEL_SETTINGS);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(apiRequest.path(), exchange -> {
            byte[] body = """
                    {
                      "current_model": "deepseek-v4-flash",
                      "embedding_model": "gemini-embedding-2",
                      "available_models": [
                        {"id": "deepseek-v4-flash", "label": "DeepSeek Flash", "provider": "deepseek", "family": "chat"}
                      ],
                      "model_switching_enabled": true,
                      "model_switching_status": "enabled",
                      "locked_model": "deepseek-v4-pro"
                    }
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        var provider = new SettingsServiceModelSelectionProvider(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                800,
                "deepseek-v4-pro",
                new ObjectMapper()
        );

        ModelSelection selection = provider.selectForUser("u1");

        assertThat(selection.chatModel()).isEqualTo("deepseek-v4-pro");
        assertThat(selection.source()).isEqualTo("conversation-fallback");
        assertThat(selection.metadata()).containsEntry("reason", "settings_invalid_model_switching_status");
    }
}
