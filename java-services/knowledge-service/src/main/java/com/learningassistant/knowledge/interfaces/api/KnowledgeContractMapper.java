package com.learningassistant.knowledge.interfaces.api;

import com.learningassistant.contracts.generated.Contracts.IngestResponse;
import com.learningassistant.contracts.generated.Contracts.MessageResponse;
import com.learningassistant.contracts.generated.Contracts.Notebook;
import com.learningassistant.contracts.generated.Contracts.NotebookKnowledgeGenerationResponse;
import com.learningassistant.contracts.generated.Contracts.NotebookKnowledgeStatus;
import com.learningassistant.knowledge.application.KnowledgeApplicationService;
import java.time.Instant;

final class KnowledgeContractMapper {
    private KnowledgeContractMapper() {
    }

    static Notebook notebook(KnowledgeApplicationService.NotebookView view) {
        return new Notebook(
                instantString(view.createdAt()),
                view.description(),
                view.docCount(),
                view.icon(),
                view.id(),
                view.name()
        );
    }

    static NotebookKnowledgeStatus knowledgeStatus(KnowledgeApplicationService.NotebookKnowledgeStatus status) {
        return new NotebookKnowledgeStatus(
                boundedInt(status.chapterCount()),
                status.collectionName(),
                status.coverageLevel(),
                status.coverageScore(),
                boundedInt(status.docCount()),
                status.embeddingReady(),
                boundedInt(status.examPatternCount()),
                status.missingDocTypes(),
                boundedInt(status.pdfCount()),
                boundedInt(status.personalDocCount()),
                boundedInt(status.personalPdfCount()),
                status.personalReady(),
                boundedInt(status.personalUrlCount()),
                boundedInt(status.questionCount()),
                status.retrievalReady(),
                boundedInt(status.sharedDocCount()),
                status.subjectId(),
                status.suggestedActions(),
                boundedInt(status.urlCount())
        );
    }

    static NotebookKnowledgeGenerationResponse generation(
            KnowledgeApplicationService.NotebookKnowledgeGenerationResult result
    ) {
        return new NotebookKnowledgeGenerationResponse(
                result.chapterTitles(),
                result.chapters(),
                result.message(),
                result.subjectId(),
                result.subjectName(),
                result.totalChunks()
        );
    }

    static IngestResponse pdfIngest(KnowledgeApplicationService.PdfIngestResult result) {
        return new IngestResponse(
                result.filename(),
                result.totalChunks(),
                result.mappedChunks(),
                result.message(),
                result.subjectId(),
                null,
                result.totalChunks(),
                result.totalPages(),
                null,
                result.unmappedChunks()
        );
    }

    static IngestResponse urlIngest(KnowledgeApplicationService.UrlIngestResult result) {
        return new IngestResponse(
                null,
                result.totalChunks(),
                result.mappedChunks(),
                result.message(),
                result.subjectId(),
                result.successfulUrls(),
                result.totalChunks(),
                null,
                result.totalUrls(),
                result.unmappedChunks()
        );
    }

    static MessageResponse message(String message) {
        return new MessageResponse(message);
    }

    static MessageResponse message(KnowledgeApplicationService.DeleteNotebookResult result) {
        return new MessageResponse(result == null ? "" : result.message());
    }

    private static String instantString(Instant instant) {
        return instant == null ? null : instant.toString();
    }

    private static int boundedInt(long value) {
        return (int) Math.max(0, Math.min(Integer.MAX_VALUE, value));
    }
}
