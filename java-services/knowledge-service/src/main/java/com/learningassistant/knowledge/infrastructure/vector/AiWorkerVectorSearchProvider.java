package com.learningassistant.knowledge.infrastructure.vector;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.EvidenceChunk;
import com.learningassistant.contracts.generated.Contracts.RetrievalContext;
import com.learningassistant.knowledge.application.VectorSearchProvider;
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
public class AiWorkerVectorSearchProvider implements VectorSearchProvider {
    private static final Logger LOGGER = LoggerFactory.getLogger(AiWorkerVectorSearchProvider.class);

    private final String aiWorkerServiceUrl;
    private final long timeoutMs;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public AiWorkerVectorSearchProvider(
            @Value("${learning.ai-worker.service-url:http://localhost:8201}") String aiWorkerServiceUrl,
            @Value("${learning.ai-worker.vector-search-timeout-ms:1200}") long timeoutMs,
            ObjectMapper objectMapper
    ) {
        this.aiWorkerServiceUrl = trimTrailingSlash(aiWorkerServiceUrl);
        this.timeoutMs = Math.max(250, timeoutMs);
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(this.timeoutMs))
                .build();
        this.objectMapper = objectMapper;
    }

    @Override
    public VectorSearchResult search(String notebookId, String userId, String query, int topK) {
        String normalizedNotebookId = text(notebookId);
        if (text(query).isBlank()) {
            return VectorSearchResult.empty(normalizedNotebookId);
        }
        try {
            Map<String, Object> queryParams = new LinkedHashMap<>();
            queryParams.put("notebook_id", text(normalizedNotebookId));
            queryParams.put("user_id", text(userId));
            queryParams.put("query", text(query));
            queryParams.put("top_k", Math.max(1, topK));
            Contracts.ApiOperation operation = Contracts.InternalApiOperations.SEARCH_AI_WORKER_PGVECTOR;
            Contracts.ApiRequest apiRequest = Contracts.buildRequest(
                    operation,
                    Map.of(),
                    queryParams
            );
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(aiWorkerServiceUrl + apiRequest.path()))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .method(apiRequest.method(), HttpRequest.BodyPublishers.noBody())
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (!Contracts.isExpectedSuccessStatus(apiRequest, response.statusCode())) {
                LOGGER.warn("ai-worker vector search returned status {} for notebook {}", response.statusCode(), normalizedNotebookId);
                return VectorSearchResult.empty(normalizedNotebookId);
            }
            return fromBody(normalizedNotebookId, response.body());
        } catch (Exception exc) {
            LOGGER.warn("ai-worker vector search failed for notebook {}", normalizedNotebookId, exc);
            return VectorSearchResult.empty(normalizedNotebookId);
        }
    }

    private VectorSearchResult fromBody(String fallbackNotebookId, String body) throws java.io.IOException {
        RetrievalContext payload = objectMapper.readValue(body == null ? "{}" : body, RetrievalContext.class);
        String responseNotebookId = text(payload.notebookId());
        if (!responseNotebookId.isBlank() && !responseNotebookId.equals(fallbackNotebookId)) {
            LOGGER.warn("ai-worker vector search returned notebook {} while {} was requested", responseNotebookId, fallbackNotebookId);
            return VectorSearchResult.empty(fallbackNotebookId);
        }
        String notebookId = responseNotebookId.isBlank() ? fallbackNotebookId : responseNotebookId;
        List<VectorChunk> chunks = (payload.chunks() == null ? List.<EvidenceChunk>of() : payload.chunks()).stream()
                .map(this::chunkFromContract)
                .filter(chunk -> !chunk.id().isBlank() && !chunk.text().isBlank())
                .toList();
        Map<String, Object> metadata = payload.metadata() == null
                ? Map.of("provider", "ai-worker-pgvector")
                : new LinkedHashMap<>(payload.metadata());
        return new VectorSearchResult(notebookId, chunks, metadata);
    }

    private VectorChunk chunkFromContract(EvidenceChunk item) {
        return new VectorChunk(
                text(item.id()),
                text(item.sourceType()),
                text(item.sourceId()),
                text(item.text()),
                item.score() == null ? 0.0d : item.score(),
                item.metadata() == null ? Map.of() : new LinkedHashMap<>(item.metadata())
        );
    }

    private String trimTrailingSlash(String url) {
        String normalized = text(url);
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized.isBlank() ? "http://localhost:8201" : normalized;
    }

    private String text(Object value) {
        return String.valueOf(value == null ? "" : value).trim();
    }
}
