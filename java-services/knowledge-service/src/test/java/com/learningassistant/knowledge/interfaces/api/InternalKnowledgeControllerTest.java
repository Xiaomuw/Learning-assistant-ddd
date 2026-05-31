package com.learningassistant.knowledge.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.EmbeddingReadyRequest;
import com.learningassistant.knowledge.application.KnowledgeApplicationService;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

class InternalKnowledgeControllerTest {
    private final KnowledgeApplicationService knowledgeApplicationService = mock(KnowledgeApplicationService.class);
    private final InternalKnowledgeController controller = new InternalKnowledgeController(knowledgeApplicationService);
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void internalKnowledgeRoutesStayAlignedWithGeneratedOpenApiOperations() throws Exception {
        assertRoute(
                InternalKnowledgeController.class.getMethod(
                        "getNotebookRetrievalContext",
                        String.class,
                        String.class,
                        String.class,
                        int.class
                ),
                Contracts.InternalApiOperations.GET_NOTEBOOK_RETRIEVAL_CONTEXT
        );
        assertRoute(
                InternalKnowledgeController.class.getMethod("listEmbeddingBacklog", String.class, int.class),
                Contracts.InternalApiOperations.LIST_KNOWLEDGE_EMBEDDING_BACKLOG
        );
        assertRoute(
                InternalKnowledgeController.class.getMethod(
                        "markEmbeddingReady",
                        String.class,
                        EmbeddingReadyRequest.class
                ),
                Contracts.InternalApiOperations.MARK_KNOWLEDGE_EMBEDDING_READY
        );
    }

    @Test
    void retrievalContextUsesGeneratedContractResponse() throws Exception {
        when(knowledgeApplicationService.getRetrievalContext("nb1", "u1", "binary tree", 3))
                .thenReturn(new KnowledgeApplicationService.RetrievalContext(
                        "nb1",
                        List.of(new KnowledgeApplicationService.EvidenceChunkView(
                                "chunk1",
                                "pdf",
                                "doc1",
                                "A binary tree has at most two children.",
                                0.87,
                                Map.of("page", 2)
                        )),
                        Map.of("provider", "pgvector")
                ));

        var response = controller.getNotebookRetrievalContext("nb1", "u1", "binary tree", 3);
        var json = objectMapper.readTree(objectMapper.writeValueAsString(response));

        assertThat(response.notebookId()).isEqualTo("nb1");
        assertThat(response.chunks()).singleElement().satisfies(chunk -> {
            assertThat(chunk.id()).isEqualTo("chunk1");
            assertThat(chunk.sourceType()).isEqualTo("pdf");
            assertThat(chunk.sourceId()).isEqualTo("doc1");
            assertThat(chunk.score()).isEqualTo(0.87);
        });
        assertThat(json.get("notebook_id").asText()).isEqualTo("nb1");
        assertThat(json.get("metadata").get("provider").asText()).isEqualTo("pgvector");
        assertThat(json.get("chunks").get(0).get("source_type").asText()).isEqualTo("pdf");
        assertThat(json.get("chunks").get(0).get("source_id").asText()).isEqualTo("doc1");
    }

    @Test
    void embeddingBacklogUsesGeneratedContractResponse() throws Exception {
        Instant embeddedAt = Instant.parse("2026-05-17T07:20:00Z");
        when(knowledgeApplicationService.listPendingEmbeddingChunks("nb1", 10))
                .thenReturn(new KnowledgeApplicationService.EmbeddingBacklog(List.of(
                        new KnowledgeApplicationService.EmbeddingChunkView(
                                "chunk1",
                                "nb1",
                                "url",
                                "source1",
                                "vec1",
                                Contracts.EmbeddingChunkStatuses.PENDING,
                                "models/gemini-embedding-2",
                                embeddedAt,
                                "Graph traversal notes",
                                Map.of("ordinal", 1)
                        )
                )));

        var response = controller.listEmbeddingBacklog("nb1", 10);
        var json = objectMapper.readTree(objectMapper.writeValueAsString(response));

        assertThat(response.chunks()).singleElement().satisfies(chunk -> {
            assertThat(chunk.id()).isEqualTo("chunk1");
            assertThat(chunk.notebookId()).isEqualTo("nb1");
            assertThat(chunk.vectorId()).isEqualTo("vec1");
            assertThat(chunk.embeddedAt()).isEqualTo("2026-05-17T07:20:00Z");
        });
        assertThat(json.get("chunks").get(0).get("notebook_id").asText()).isEqualTo("nb1");
        assertThat(json.get("chunks").get(0).get("embedding_status").asText())
                .isEqualTo(Contracts.EmbeddingChunkStatuses.PENDING);
        assertThat(json.get("chunks").get(0).get("embedded_at").asText()).isEqualTo("2026-05-17T07:20:00Z");
    }

    @Test
    void markEmbeddingReadyUsesGeneratedRequestAndResponseContracts() throws Exception {
        Map<String, Object> metadata = Map.of("provider", "pgvector");
        when(knowledgeApplicationService.markEmbeddingReady(
                "chunk1",
                "vec1",
                "models/gemini-embedding-2",
                metadata
        )).thenReturn(new KnowledgeApplicationService.EmbeddingChunkView(
                "chunk1",
                "nb1",
                "pdf",
                "source1",
                "vec1",
                Contracts.EmbeddingChunkStatuses.READY,
                "models/gemini-embedding-2",
                Instant.parse("2026-05-17T07:21:00Z"),
                "Segment trees support range queries.",
                metadata
        ));

        var response = controller.markEmbeddingReady(
                "chunk1",
                new EmbeddingReadyRequest("models/gemini-embedding-2", metadata, "vec1")
        );
        var json = objectMapper.readTree(objectMapper.writeValueAsString(response));

        verify(knowledgeApplicationService).markEmbeddingReady(
                "chunk1",
                "vec1",
                "models/gemini-embedding-2",
                metadata
        );
        assertThat(response.embeddingStatus()).isEqualTo(Contracts.EmbeddingChunkStatuses.READY);
        assertThat(response.vectorId()).isEqualTo("vec1");
        assertThat(json.get("embedding_model").asText()).isEqualTo("models/gemini-embedding-2");
        assertThat(json.get("vector_id").asText()).isEqualTo("vec1");
    }

    private void assertRoute(Method method, Contracts.ApiOperation operation) {
        assertThat(prefixedMethodPath(method, operation.method())).containsExactly(operation.path());
        assertPathVariableNames(method, operation);
        assertRequestParamNames(method, operation);
        assertThat(operation.successStatuses()).containsExactly(200);
    }

    private String[] prefixedMethodPath(Method method, String httpMethod) {
        String prefix = mappingPath(
                InternalKnowledgeController.class.getAnnotation(RequestMapping.class).value(),
                InternalKnowledgeController.class.getAnnotation(RequestMapping.class).path()
        )[0];
        return Arrays.stream(methodPath(method, httpMethod))
                .map(path -> prefix + path)
                .toArray(String[]::new);
    }

    private String[] methodPath(Method method, String httpMethod) {
        return switch (httpMethod) {
            case "GET" -> mappingPath(
                    method.getAnnotation(GetMapping.class).value(),
                    method.getAnnotation(GetMapping.class).path()
            );
            case "POST" -> mappingPath(
                    method.getAnnotation(PostMapping.class).value(),
                    method.getAnnotation(PostMapping.class).path()
            );
            default -> throw new IllegalArgumentException("Unsupported HTTP method in contract: " + httpMethod);
        };
    }

    private String[] mappingPath(String[] value, String[] path) {
        return value.length == 0 ? path : value;
    }

    private void assertPathVariableNames(Method method, Contracts.ApiOperation operation) {
        List<String> pathVariableNames = Arrays.stream(method.getParameters())
                .flatMap(parameter -> Arrays.stream(parameter.getAnnotationsByType(PathVariable.class)))
                .map(this::pathVariableName)
                .toList();

        assertThat(pathVariableNames).containsExactlyElementsOf(operation.pathParameters());
    }

    private String pathVariableName(PathVariable annotation) {
        return annotation.name().isBlank() ? annotation.value() : annotation.name();
    }

    private void assertRequestParamNames(Method method, Contracts.ApiOperation operation) {
        List<String> requestParamNames = Arrays.stream(method.getParameters())
                .flatMap(parameter -> Arrays.stream(parameter.getAnnotationsByType(RequestParam.class)))
                .map(this::requestParamName)
                .toList();

        assertThat(requestParamNames).containsExactlyInAnyOrderElementsOf(operation.queryParameters());
    }

    private String requestParamName(RequestParam annotation) {
        return annotation.name().isBlank() ? annotation.value() : annotation.name();
    }
}
