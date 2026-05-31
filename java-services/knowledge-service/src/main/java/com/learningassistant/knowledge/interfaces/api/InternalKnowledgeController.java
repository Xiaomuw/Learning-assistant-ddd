package com.learningassistant.knowledge.interfaces.api;

import com.learningassistant.contracts.generated.Contracts.EmbeddingBacklog;
import com.learningassistant.contracts.generated.Contracts.EmbeddingChunk;
import com.learningassistant.contracts.generated.Contracts.EmbeddingReadyRequest;
import com.learningassistant.contracts.generated.Contracts.EvidenceChunk;
import com.learningassistant.contracts.generated.Contracts.RetrievalContext;
import com.learningassistant.knowledge.application.KnowledgeApplicationService;
import java.time.Instant;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/knowledge")
public class InternalKnowledgeController {
    private final KnowledgeApplicationService knowledgeApplicationService;

    public InternalKnowledgeController(KnowledgeApplicationService knowledgeApplicationService) {
        this.knowledgeApplicationService = knowledgeApplicationService;
    }

    @GetMapping("/notebooks/{notebook_id}/retrieval-context")
    public RetrievalContext getNotebookRetrievalContext(
            @PathVariable("notebook_id") String notebookId,
            @RequestParam(name = "user_id", defaultValue = "") String userId,
            @RequestParam("query") String query,
            @RequestParam(name = "top_k", defaultValue = "5") int topK
    ) {
        return toRetrievalContext(
                knowledgeApplicationService.getRetrievalContext(notebookId, userId, query, topK)
        );
    }

    @GetMapping("/embedding/backlog")
    public EmbeddingBacklog listEmbeddingBacklog(
            @RequestParam(name = "notebook_id", defaultValue = "") String notebookId,
            @RequestParam(name = "limit", defaultValue = "100") int limit
    ) {
        return toEmbeddingBacklog(
                knowledgeApplicationService.listPendingEmbeddingChunks(notebookId, limit)
        );
    }

    @PostMapping("/embedding/chunks/{chunk_id}/ready")
    public EmbeddingChunk markEmbeddingReady(
            @PathVariable("chunk_id") String chunkId,
            @RequestBody EmbeddingReadyRequest request
    ) {
        return toEmbeddingChunk(
                knowledgeApplicationService.markEmbeddingReady(
                        chunkId,
                        request.vectorId(),
                        request.embeddingModel(),
                        request.metadata()
                )
        );
    }

    private static RetrievalContext toRetrievalContext(KnowledgeApplicationService.RetrievalContext context) {
        return new RetrievalContext(
                context.chunks().stream().map(InternalKnowledgeController::toEvidenceChunk).toList(),
                context.metadata(),
                context.notebookId()
        );
    }

    private static EvidenceChunk toEvidenceChunk(KnowledgeApplicationService.EvidenceChunkView chunk) {
        return new EvidenceChunk(
                chunk.id(),
                chunk.metadata(),
                chunk.score(),
                chunk.sourceId(),
                chunk.sourceType(),
                chunk.text()
        );
    }

    private static EmbeddingBacklog toEmbeddingBacklog(KnowledgeApplicationService.EmbeddingBacklog backlog) {
        return new EmbeddingBacklog(backlog.chunks().stream().map(InternalKnowledgeController::toEmbeddingChunk).toList());
    }

    private static EmbeddingChunk toEmbeddingChunk(KnowledgeApplicationService.EmbeddingChunkView chunk) {
        return new EmbeddingChunk(
                instantToString(chunk.embeddedAt()),
                chunk.embeddingModel(),
                chunk.embeddingStatus(),
                chunk.id(),
                chunk.metadata(),
                chunk.notebookId(),
                chunk.sourceId(),
                chunk.sourceType(),
                chunk.text(),
                chunk.vectorId()
        );
    }

    private static String instantToString(Instant instant) {
        return instant == null ? null : instant.toString();
    }
}
