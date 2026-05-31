package com.learningassistant.conversation.infrastructure.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.conversation.application.KnowledgeRetrievalProvider;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class KnowledgeServiceRetrievalProvider implements KnowledgeRetrievalProvider {
    private static final Logger LOGGER = LoggerFactory.getLogger(KnowledgeServiceRetrievalProvider.class);

    private final String knowledgeServiceUrl;
    private final long timeoutMs;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public KnowledgeServiceRetrievalProvider(
            @Value("${learning.knowledge.service-url:http://localhost:8102}") String knowledgeServiceUrl,
            @Value("${learning.knowledge.retrieval-timeout-ms:1000}") long timeoutMs,
            ObjectMapper objectMapper
    ) {
        this.knowledgeServiceUrl = trimTrailingSlash(knowledgeServiceUrl);
        this.timeoutMs = Math.max(250, timeoutMs);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(this.timeoutMs))
                .build();
        this.objectMapper = objectMapper;
    }

    @Override
    public RetrievalContext retrieve(String userId, String notebookId, String query, int topK) {
        String normalizedNotebookId = text(notebookId).isBlank() ? "data-structure" : text(notebookId);
        try {
            Map<String, Object> queryParams = new LinkedHashMap<>();
            queryParams.put("query", text(query));
            queryParams.put("user_id", text(userId));
            queryParams.put("top_k", Math.max(1, topK));
            Contracts.ApiOperation operation = Contracts.InternalApiOperations.GET_NOTEBOOK_RETRIEVAL_CONTEXT;
            Contracts.ApiRequest apiRequest = Contracts.buildRequest(
                    operation,
                    Map.of("notebook_id", normalizedNotebookId),
                    queryParams
            );
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(knowledgeServiceUrl + apiRequest.path()))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .method(apiRequest.method(), HttpRequest.BodyPublishers.noBody())
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (!Contracts.isExpectedSuccessStatus(apiRequest, response.statusCode())) {
                LOGGER.warn("knowledge-service retrieval returned status {} for notebook {}", response.statusCode(), normalizedNotebookId);
                return RetrievalContext.empty(normalizedNotebookId);
            }
            return fromBody(normalizedNotebookId, response.body());
        } catch (Exception exc) {
            LOGGER.warn("knowledge-service retrieval failed for notebook {}", normalizedNotebookId, exc);
            return RetrievalContext.empty(normalizedNotebookId);
        }
    }

    private RetrievalContext fromBody(String fallbackNotebookId, String body) throws java.io.IOException {
        com.learningassistant.contracts.generated.Contracts.RetrievalContext payload = objectMapper.readValue(
                body == null ? "{}" : body,
                com.learningassistant.contracts.generated.Contracts.RetrievalContext.class
        );
        String responseNotebookId = text(payload.notebookId());
        if (!responseNotebookId.isBlank() && !responseNotebookId.equals(fallbackNotebookId)) {
            LOGGER.warn("knowledge-service retrieval returned notebook {} while {} was requested", responseNotebookId, fallbackNotebookId);
            return RetrievalContext.empty(fallbackNotebookId);
        }
        String notebookId = responseNotebookId.isBlank() ? fallbackNotebookId : responseNotebookId;
        List<EvidenceChunk> chunks = list(payload.chunks()).stream()
                .map(this::chunkFromMap)
                .filter(chunk -> !chunk.id().isBlank() && !chunk.text().isBlank())
                .toList();
        Map<String, Object> metadata = payload.metadata() == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(payload.metadata());
        metadata.putIfAbsent("provider", "knowledge-service");
        metadata.put("chunk_count", chunks.size());
        return new RetrievalContext(notebookId, chunks, metadata);
    }

    private EvidenceChunk chunkFromMap(com.learningassistant.contracts.generated.Contracts.EvidenceChunk item) {
        return new EvidenceChunk(
                text(item.id()),
                text(item.sourceType()),
                text(item.sourceId()),
                text(item.text()),
                number(item.score()),
                item.metadata() == null ? Map.of() : new LinkedHashMap<>(item.metadata())
        );
    }

    private List<com.learningassistant.contracts.generated.Contracts.EvidenceChunk> list(
            List<com.learningassistant.contracts.generated.Contracts.EvidenceChunk> value
    ) {
        return value == null ? List.of() : value;
    }

    private double number(Object value) {
        return value instanceof Number number ? number.doubleValue() : 0.0d;
    }

    private String trimTrailingSlash(String url) {
        String normalized = text(url);
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized.isBlank() ? "http://localhost:8102" : normalized;
    }

    private String text(Object value) {
        return String.valueOf(value == null ? "" : value).trim();
    }
}
