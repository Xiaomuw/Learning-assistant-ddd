package com.learningassistant.conversation.infrastructure.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.conversation.application.KnowledgeRetrievalProvider.RetrievalContext;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class KnowledgeServiceRetrievalProviderTest {
    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void parsesGeneratedRetrievalContextContract() throws IOException {
        AtomicReference<String> requestPath = new AtomicReference<>("");
        AtomicReference<String> requestMethod = new AtomicReference<>("");
        AtomicReference<Map<String, String>> queryParams = new AtomicReference<>(Map.of());
        Contracts.ApiRequest apiRequest = Contracts.buildRequest(
                Contracts.InternalApiOperations.GET_NOTEBOOK_RETRIEVAL_CONTEXT,
                Map.of("notebook_id", "notebook-a")
        );
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(apiRequest.path(), exchange -> {
            requestMethod.set(exchange.getRequestMethod());
            requestPath.set(exchange.getRequestURI().getPath());
            queryParams.set(parseQuery(exchange.getRequestURI().getRawQuery()));
            byte[] body = """
                    {
                      "notebook_id": "notebook-a",
                      "metadata": {"provider": "knowledge-service-local", "retrieval_runtime": "kb_chunk_text", "chunk_count": 2},
                      "chunks": [
                        {
                          "id": "chunk-1",
                          "source_type": "pdf",
                          "source_id": "doc.pdf",
                          "text": "HTTP uses request and response messages.",
                          "score": 0.91,
                          "metadata": {"page": 2, "visibility": "personal"}
                        },
                        {
                          "id": "",
                          "source_type": "pdf",
                          "source_id": "doc.pdf",
                          "text": "ignored because chunk id is blank",
                          "score": 0.2,
                          "metadata": {}
                        }
                      ]
                    }
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        var provider = new KnowledgeServiceRetrievalProvider(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                800,
                new ObjectMapper()
        );

        RetrievalContext context = provider.retrieve(" u1 ", "notebook-a", "HTTP 协议", 3);

        assertThat(apiRequest.successStatuses()).containsExactly(200);
        assertThat(Contracts.isExpectedSuccessStatus(apiRequest, 200)).isTrue();
        assertThat(Contracts.isExpectedSuccessStatus(apiRequest, 201)).isFalse();
        assertThat(context.notebookId()).isEqualTo("notebook-a");
        assertThat(context.metadata())
                .containsEntry("provider", "knowledge-service-local")
                .containsEntry("retrieval_runtime", "kb_chunk_text")
                .containsEntry("chunk_count", 1);
        assertThat(context.chunks()).hasSize(1);
        assertThat(context.chunks().getFirst().id()).isEqualTo("chunk-1");
        assertThat(context.chunks().getFirst().sourceType()).isEqualTo("pdf");
        assertThat(context.chunks().getFirst().sourceId()).isEqualTo("doc.pdf");
        assertThat(context.chunks().getFirst().score()).isEqualTo(0.91d);
        assertThat(context.chunks().getFirst().metadata())
                .containsEntry("page", 2)
                .containsEntry("visibility", "personal");
        assertThat(requestMethod).hasValue(apiRequest.method());
        assertThat(requestPath).hasValue(apiRequest.path());
        assertThat(queryParams.get())
                .containsEntry("user_id", "u1")
                .containsEntry("query", "HTTP 协议")
                .containsEntry("top_k", "3");
    }

    @Test
    void fallsBackWhenRetrievalResponseDoesNotMatchContract() throws IOException {
        Contracts.ApiRequest apiRequest = Contracts.buildRequest(
                Contracts.InternalApiOperations.GET_NOTEBOOK_RETRIEVAL_CONTEXT,
                Map.of("notebook_id", "notebook-a")
        );
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(apiRequest.path(), exchange -> {
            byte[] body = "{\"notebook_id\":\"notebook-a\",\"chunks\":{}}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        var provider = new KnowledgeServiceRetrievalProvider(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                800,
                new ObjectMapper()
        );

        RetrievalContext context = provider.retrieve("u1", "notebook-a", "HTTP", 3);

        assertThat(context.notebookId()).isEqualTo("notebook-a");
        assertThat(context.chunks()).isEmpty();
        assertThat(context.metadata()).isEmpty();
    }

    @Test
    void fallsBackWhenRetrievalResponseUsesNonContractSuccessStatus() throws IOException {
        Contracts.ApiRequest apiRequest = Contracts.buildRequest(
                Contracts.InternalApiOperations.GET_NOTEBOOK_RETRIEVAL_CONTEXT,
                Map.of("notebook_id", "notebook-a")
        );
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(apiRequest.path(), exchange -> {
            byte[] body = """
                    {
                      "notebook_id": "notebook-a",
                      "metadata": {"provider": "knowledge-service-local"},
                      "chunks": [
                        {"id": "chunk-1", "source_type": "pdf", "source_id": "doc.pdf", "text": "HTTP", "score": 0.91, "metadata": {}}
                      ]
                    }
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(201, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        var provider = new KnowledgeServiceRetrievalProvider(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                800,
                new ObjectMapper()
        );

        RetrievalContext context = provider.retrieve("u1", "notebook-a", "HTTP", 3);

        assertThat(context.notebookId()).isEqualTo("notebook-a");
        assertThat(context.chunks()).isEmpty();
        assertThat(context.metadata()).isEmpty();
    }

    @Test
    void rejectsRetrievalContextForDifferentNotebook() throws IOException {
        Contracts.ApiRequest apiRequest = Contracts.buildRequest(
                Contracts.InternalApiOperations.GET_NOTEBOOK_RETRIEVAL_CONTEXT,
                Map.of("notebook_id", "notebook-a")
        );
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(apiRequest.path(), exchange -> {
            byte[] body = """
                    {
                      "notebook_id": "notebook-b",
                      "metadata": {"provider": "knowledge-service-local", "retrieval_runtime": "pgvector"},
                      "chunks": [
                        {"id": "chunk-cross-notebook", "source_type": "pdf", "source_id": "other.pdf", "text": "Wrong notebook evidence", "score": 0.99, "metadata": {}}
                      ]
                    }
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        var provider = new KnowledgeServiceRetrievalProvider(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                800,
                new ObjectMapper()
        );

        RetrievalContext context = provider.retrieve("u1", "notebook-a", "HTTP", 3);

        assertThat(context.notebookId()).isEqualTo("notebook-a");
        assertThat(context.chunks()).isEmpty();
        assertThat(context.metadata()).isEmpty();
    }

    private Map<String, String> parseQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return Map.of();
        }
        Map<String, String> values = new LinkedHashMap<>();
        for (String pair : rawQuery.split("&")) {
            String[] parts = pair.split("=", 2);
            String key = decode(parts[0]);
            String value = parts.length == 2 ? decode(parts[1]) : "";
            values.put(key, value);
        }
        return values;
    }

    private String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }
}
