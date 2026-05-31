package com.learningassistant.knowledge.infrastructure.vector;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class AiWorkerVectorSearchProviderTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void parsesAiWorkerVectorSearchUsingGeneratedRetrievalContextContract() throws IOException {
        AtomicReference<String> requestPath = new AtomicReference<>("");
        AtomicReference<String> requestMethod = new AtomicReference<>("");
        AtomicReference<String> requestQuery = new AtomicReference<>("");
        Contracts.ApiRequest apiRequest = Contracts.buildRequest(Contracts.InternalApiOperations.SEARCH_AI_WORKER_PGVECTOR);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(apiRequest.path(), exchange -> {
            requestMethod.set(exchange.getRequestMethod());
            requestPath.set(exchange.getRequestURI().getPath());
            requestQuery.set(URLDecoder.decode(exchange.getRequestURI().getRawQuery(), StandardCharsets.UTF_8));
            byte[] body = objectMapper.writeValueAsBytes(Map.of(
                    "notebook_id", "data-structure",
                    "metadata", Map.of(
                            "provider", "ai-worker-pgvector",
                            "retrieval_runtime", "pgvector",
                            "chunk_count", 2
                    ),
                    "chunks", List.of(
                            Map.of(
                                    "id", "vector-1",
                                    "source_type", "url",
                                    "source_id", "u1:source",
                                    "text", "HTTP vector result",
                                    "score", 0.95,
                                    "metadata", Map.of("retrieval_runtime", "pgvector", "user_id", "u1")
                            ),
                            Map.of(
                                    "id", "blank-text",
                                    "source_type", "url",
                                    "source_id", "u1:blank",
                                    "text", "",
                                    "score", 0.7,
                                    "metadata", Map.of()
                            )
                    )
            ));
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        var provider = new AiWorkerVectorSearchProvider(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                800,
                objectMapper
        );

        var result = provider.search("data-structure", "u1", "HTTP 协议", 3);

        assertThat(apiRequest.successStatuses()).containsExactly(200);
        assertThat(Contracts.isExpectedSuccessStatus(apiRequest, 200)).isTrue();
        assertThat(Contracts.isExpectedSuccessStatus(apiRequest, 201)).isFalse();
        assertThat(requestMethod).hasValue(apiRequest.method());
        assertThat(requestPath).hasValue(apiRequest.path());
        assertThat(requestQuery.get())
                .contains("notebook_id=data-structure")
                .contains("user_id=u1")
                .contains("query=HTTP 协议")
                .contains("top_k=3");
        assertThat(result.notebookId()).isEqualTo("data-structure");
        assertThat(result.metadata())
                .containsEntry("provider", "ai-worker-pgvector")
                .containsEntry("retrieval_runtime", "pgvector")
                .containsEntry("chunk_count", 2);
        assertThat(result.chunks()).hasSize(1);
        assertThat(result.chunks().getFirst().id()).isEqualTo("vector-1");
        assertThat(result.chunks().getFirst().sourceType()).isEqualTo("url");
        assertThat(result.chunks().getFirst().sourceId()).isEqualTo("u1:source");
        assertThat(result.chunks().getFirst().score()).isEqualTo(0.95);
        assertThat(result.chunks().getFirst().metadata()).containsEntry("retrieval_runtime", "pgvector");
    }

    @Test
    void rejectsAiWorkerVectorSearchNonContractSuccessStatus() throws IOException {
        Contracts.ApiRequest apiRequest = Contracts.buildRequest(Contracts.InternalApiOperations.SEARCH_AI_WORKER_PGVECTOR);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(apiRequest.path(), exchange -> {
            byte[] body = objectMapper.writeValueAsBytes(Map.of(
                    "notebook_id", "data-structure",
                    "metadata", Map.of("provider", "ai-worker-pgvector"),
                    "chunks", List.of(Map.of(
                            "id", "vector-1",
                            "source_type", "url",
                            "source_id", "u1:source",
                            "text", "HTTP vector result",
                            "score", 0.95,
                            "metadata", Map.of()
                    ))
            ));
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(201, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        var provider = new AiWorkerVectorSearchProvider(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                800,
                objectMapper
        );

        var result = provider.search("data-structure", "u1", "HTTP 协议", 3);

        assertThat(result.notebookId()).isEqualTo("data-structure");
        assertThat(result.chunks()).isEmpty();
        assertThat(result.metadata()).isEmpty();
    }

    @Test
    void rejectsAiWorkerVectorSearchForDifferentNotebook() throws IOException {
        Contracts.ApiRequest apiRequest = Contracts.buildRequest(Contracts.InternalApiOperations.SEARCH_AI_WORKER_PGVECTOR);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(apiRequest.path(), exchange -> {
            byte[] body = objectMapper.writeValueAsBytes(Map.of(
                    "notebook_id", "other-notebook",
                    "metadata", Map.of("provider", "ai-worker-pgvector", "retrieval_runtime", "pgvector"),
                    "chunks", List.of(Map.of(
                            "id", "vector-cross-notebook",
                            "source_type", "url",
                            "source_id", "u1:source",
                            "text", "Wrong notebook vector result",
                            "score", 0.95,
                            "metadata", Map.of("retrieval_runtime", "pgvector", "notebook_id", "other-notebook")
                    ))
            ));
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        var provider = new AiWorkerVectorSearchProvider(
                "http://127.0.0.1:" + server.getAddress().getPort(),
                800,
                objectMapper
        );

        var result = provider.search("data-structure", "u1", "HTTP 协议", 3);

        assertThat(result.notebookId()).isEqualTo("data-structure");
        assertThat(result.chunks()).isEmpty();
        assertThat(result.metadata()).isEmpty();
    }
}
