package com.learningassistant.knowledge.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.knowledge.domain.KnowledgeChunk;
import com.learningassistant.knowledge.domain.KnowledgeChunkRepository;
import com.learningassistant.knowledge.domain.KnowledgeNotebook;
import com.learningassistant.knowledge.domain.KnowledgeNotebookRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class KnowledgeApplicationServiceTest {
    private InMemoryNotebookRepository notebookRepository;
    private InMemoryChunkRepository chunkRepository;
    private FakeUrlTextFetcher urlTextFetcher;
    private FakePdfTextExtractor pdfTextExtractor;
    private FakeVectorSearchProvider vectorSearchProvider;
    private KnowledgeApplicationService service;

    @BeforeEach
    void setUp() {
        notebookRepository = new InMemoryNotebookRepository();
        chunkRepository = new InMemoryChunkRepository();
        urlTextFetcher = new FakeUrlTextFetcher();
        pdfTextExtractor = new FakePdfTextExtractor();
        vectorSearchProvider = new FakeVectorSearchProvider();
        service = new KnowledgeApplicationService(
                notebookRepository,
                chunkRepository,
                urlTextFetcher,
                pdfTextExtractor,
                vectorSearchProvider,
                new KnowledgeRetrievalProperties(true)
        );
        notebookRepository.save(new KnowledgeNotebook(
                "data-structure",
                "",
                "数据结构与算法",
                "tree",
                "线性表、树、图等",
                true,
                Instant.parse("2026-01-01T00:00:00Z"),
                Instant.parse("2026-01-01T00:00:00Z")
        ));
    }

    @Test
    void listIncludesSystemNotebookAndUserNotebookWithDocCounts() {
        var created = service.createNotebook("u1", "我的笔记", "book", "自定义");
        chunkRepository.add(new KnowledgeChunk("c1", created.id(), "notebook", "doc-1", "HTTP 是应用层协议", 0.8, Map.of()));

        var notebooks = service.listNotebooks("u1");

        assertThat(notebooks).extracting(KnowledgeApplicationService.NotebookView::id)
                .contains("data-structure", created.id());
        assertThat(notebooks.stream().filter(item -> item.id().equals(created.id())).findFirst())
                .get()
                .extracting(KnowledgeApplicationService.NotebookView::docCount)
                .isEqualTo(1);
    }

    @Test
    void updateAndDeleteUserNotebook() {
        var created = service.createNotebook("u1", "我的笔记", "book", "自定义");

        var updated = service.updateNotebook("u1", created.id(), "更新后的笔记", "", "新描述");
        var deleted = service.deleteNotebook("u1", created.id());

        assertThat(updated.name()).isEqualTo("更新后的笔记");
        assertThat(updated.icon()).isEqualTo("📚");
        assertThat(deleted.message()).isEqualTo("已删除 notebook");
        assertThat(service.listNotebooks("u1")).extracting(KnowledgeApplicationService.NotebookView::id)
                .doesNotContain(created.id());
    }

    @Test
    void personalNotebookReadWriteAndIngestRejectOtherUsers() {
        var created = service.createNotebook("u1", "私人笔记", "book", "只属于 u1");
        String url = "https://example.com/private-notebook";
        urlTextFetcher.put(url, "私人 URL", "私人 notebook URL 内容足够长，可以被写入知识库，但跨用户请求不应该能看到或写入这个 notebook。");

        assertThat(service.listNotebooks("u2")).extracting(KnowledgeApplicationService.NotebookView::id)
                .doesNotContain(created.id());
        assertThatThrownBy(() -> service.getNotebook("u2", created.id()))
                .isInstanceOf(KnowledgeApplicationException.class)
                .hasMessageContaining("notebook 不存在");
        assertThatThrownBy(() -> service.updateNotebook("u2", created.id(), "越权改名", "book", "不应保存"))
                .isInstanceOf(KnowledgeApplicationException.class)
                .hasMessageContaining("notebook 不存在");
        assertThatThrownBy(() -> service.deleteNotebook("u2", created.id()))
                .isInstanceOf(KnowledgeApplicationException.class)
                .hasMessageContaining("notebook 不存在");
        assertThatThrownBy(() -> service.getKnowledgeStatus("u2", created.id()))
                .isInstanceOf(KnowledgeApplicationException.class)
                .hasMessageContaining("notebook 不存在");
        assertThatThrownBy(() -> service.ingestUrls("u2", created.id(), List.of(url)))
                .isInstanceOf(KnowledgeApplicationException.class)
                .hasMessageContaining("notebook 不存在");
        assertThatThrownBy(() -> service.ingestPdf("u2", created.id(), "private.pdf", new byte[]{1}))
                .isInstanceOf(KnowledgeApplicationException.class)
                .hasMessageContaining("notebook 不存在");

        assertThat(service.getNotebook("u1", created.id()).name()).isEqualTo("私人笔记");
        assertThat(chunkRepository.countByNotebookId(created.id())).isZero();
    }

    @Test
    void systemNotebookCannotBeDeleted() {
        assertThatThrownBy(() -> service.deleteNotebook("u1", "data-structure"))
                .isInstanceOf(KnowledgeApplicationException.class)
                .hasMessageContaining("系统默认 notebook 不能删除");
    }

    @Test
    void systemNotebookCannotBeUpdated() {
        assertThatThrownBy(() -> service.updateNotebook("u1", "data-structure", "篡改系统笔记", "book", "不应保存"))
                .isInstanceOf(KnowledgeApplicationException.class)
                .hasMessageContaining("系统默认 notebook 不能修改");

        assertThat(service.getNotebook("u1", "data-structure").name()).isEqualTo("数据结构与算法");
    }

    @Test
    void manualKnowledgeGenerationRemainsForbiddenForCompatibilityEndpoint() {
        assertThatThrownBy(() -> service.generateNotebookKnowledgeBase("u1", "data-structure"))
                .isInstanceOf(KnowledgeApplicationException.class)
                .hasMessageContaining("暂不支持用户手动生成知识框架");
    }

    @Test
    void retrievalContextUsesNotebookChunksAndTopK() {
        chunkRepository.add(new KnowledgeChunk("low", "data-structure", "notebook", "doc-1", "HTTP 和网络无关", 0.2, Map.of()));
        chunkRepository.add(new KnowledgeChunk("high", "data-structure", "notebook", "doc-2", "HTTP 可作为示例文本", 0.9, Map.of("page", 1)));
        chunkRepository.add(new KnowledgeChunk("other", "computer-network", "notebook", "doc-3", "HTTP 是应用层协议", 1.0, Map.of()));

        var context = service.getRetrievalContext("data-structure", "HTTP", 1);

        assertThat(context.notebookId()).isEqualTo("data-structure");
        assertThat(context.chunks()).hasSize(1);
        assertThat(context.chunks().getFirst().id()).isEqualTo("high");
        assertThat(context.chunks().getFirst().metadata()).containsEntry("page", 1);
    }

    @Test
    void retrievalContextPrefersPgvectorChunksFromAiWorker() {
        chunkRepository.add(new KnowledgeChunk("fallback", "data-structure", "notebook", "doc-1", "HTTP fallback", 0.9, Map.of()));
        vectorSearchProvider.result = new VectorSearchProvider.VectorSearchResult(
                "data-structure",
                List.of(new VectorSearchProvider.VectorChunk(
                        "vector-1",
                        "url",
                        "u1:source",
                        "HTTP vector result",
                        0.95,
                        Map.of("retrieval_runtime", "pgvector", "notebook_id", "data-structure")
                )),
                Map.of("provider", "ai-worker-pgvector")
        );

        var context = service.getRetrievalContext("data-structure", "u1", "HTTP", 1);

        assertThat(context.chunks()).hasSize(1);
        assertThat(context.chunks().getFirst().id()).isEqualTo("vector-1");
        assertThat(context.chunks().getFirst().metadata()).containsEntry("retrieval_runtime", "pgvector");
        assertThat(context.metadata())
                .containsEntry("provider", "ai-worker-pgvector")
                .containsEntry("retrieval_runtime", "pgvector")
                .containsEntry("chunk_count", 1);
        assertThat(vectorSearchProvider.requests()).containsExactly("data-structure|u1|HTTP|1");
    }

    @Test
    void retrievalContextOverridesDriftedAiWorkerTopLevelRuntimeAfterAcceptingPgvectorChunks() {
        vectorSearchProvider.result = new VectorSearchProvider.VectorSearchResult(
                "data-structure",
                List.of(new VectorSearchProvider.VectorChunk(
                        "vector-1",
                        "url",
                        "u1:source",
                        "HTTP vector result",
                        0.95,
                        Map.of("retrieval_runtime", "pgvector", "notebook_id", "data-structure", "user_id", "u1")
                )),
                Map.of("provider", "legacy-vector-runtime", "retrieval_runtime", "keyword_fallback")
        );

        var context = service.getRetrievalContext("data-structure", "u1", "HTTP", 1);

        assertThat(context.chunks()).hasSize(1);
        assertThat(context.chunks().getFirst().id()).isEqualTo("vector-1");
        assertThat(context.metadata())
                .containsEntry("provider", "ai-worker-pgvector")
                .containsEntry("retrieval_runtime", "pgvector")
                .containsEntry("chunk_count", 1);
    }

    @Test
    void retrievalContextRejectsPgvectorChunksWithoutNotebookMetadata() {
        vectorSearchProvider.result = new VectorSearchProvider.VectorSearchResult(
                "data-structure",
                List.of(new VectorSearchProvider.VectorChunk(
                        "unscoped-vector",
                        "chapter",
                        "chapter-1",
                        "缺少 notebook 归属的共享向量证据不应被任何 notebook 接受。",
                        0.97,
                        Map.of("retrieval_runtime", "pgvector", "visibility", "shared")
                )),
                Map.of("provider", "ai-worker-pgvector")
        );

        var context = service.getRetrievalContext("data-structure", "u2", "共享章节", 5);

        assertThat(context.chunks()).isEmpty();
        assertThat(context.metadata())
                .containsEntry("provider", "knowledge-service-local")
                .containsEntry("retrieval_runtime", "kb_chunk_text");
    }

    @Test
    void retrievalContextAllowsSharedPgvectorKnowledgeChunksForAllUsers() {
        vectorSearchProvider.result = new VectorSearchProvider.VectorSearchResult(
                "data-structure",
                List.of(new VectorSearchProvider.VectorChunk(
                        "chapter-vector",
                        "chapter",
                        "chapter-1",
                        "共享章节向量证据对所有 notebook 可见用户可用。",
                        0.97,
                        Map.of("retrieval_runtime", "pgvector", "notebook_id", "data-structure", "visibility", "shared")
                )),
                Map.of("provider", "ai-worker-pgvector")
        );

        var context = service.getRetrievalContext("data-structure", "u2", "共享章节", 5);

        assertThat(context.chunks()).hasSize(1);
        assertThat(context.chunks().getFirst().id()).isEqualTo("chapter-vector");
        assertThat(context.chunks().getFirst().sourceType()).isEqualTo("chapter");
        assertThat(context.metadata()).containsEntry("retrieval_runtime", "pgvector");
    }

    @Test
    void retrievalContextRejectsOwnerlessPersonalPgvectorUploadChunks() {
        vectorSearchProvider.result = new VectorSearchProvider.VectorSearchResult(
                "data-structure",
                List.of(new VectorSearchProvider.VectorChunk(
                        "ownerless-url-vector",
                        "url",
                        "https://example.com/private",
                        "缺少 owner 元数据的上传 URL 不应作为共享向量证据返回。",
                        0.97,
                        Map.of("retrieval_runtime", "pgvector", "notebook_id", "data-structure")
                )),
                Map.of("provider", "ai-worker-pgvector")
        );

        var context = service.getRetrievalContext("data-structure", "u2", "private", 5);

        assertThat(context.chunks()).isEmpty();
        assertThat(context.metadata())
                .containsEntry("provider", "knowledge-service-local")
                .containsEntry("retrieval_runtime", "kb_chunk_text");
    }

    @Test
    void retrievalContextFiltersPgvectorChunksToRequestedNotebookAndUser() {
        vectorSearchProvider.result = new VectorSearchProvider.VectorSearchResult(
                "data-structure",
                List.of(
                        new VectorSearchProvider.VectorChunk(
                                "other-user-vector",
                                "url",
                                "u2:source",
                                "HTTP private vector from another user",
                                0.99,
                                Map.of("retrieval_runtime", "pgvector", "notebook_id", "data-structure", "user_id", "u2")
                        ),
                        new VectorSearchProvider.VectorChunk(
                                "wrong-notebook-vector",
                                "url",
                                "u1:source",
                                "HTTP vector from the wrong notebook",
                                0.98,
                                Map.of("retrieval_runtime", "pgvector", "notebook_id", "computer-network", "user_id", "u1")
                        ),
                        new VectorSearchProvider.VectorChunk(
                                "own-vector",
                                "url",
                                "u1:source",
                                "HTTP vector result owned by this user",
                                0.95,
                                Map.of("retrieval_runtime", "pgvector", "notebook_id", "data-structure", "user_id", "u1")
                        )
                ),
                Map.of("provider", "ai-worker-pgvector")
        );

        var context = service.getRetrievalContext("data-structure", "u1", "HTTP", 5);

        assertThat(context.chunks()).hasSize(1);
        assertThat(context.chunks().getFirst().id()).isEqualTo("own-vector");
    }

    @Test
    void retrievalContextRejectsPgvectorChunksWhenOwnerMetadataConflictsWithSourceId() {
        chunkRepository.add(new KnowledgeChunk("fallback", "data-structure", "notebook", "doc-1", "HTTP fallback", 0.9, Map.of()));
        vectorSearchProvider.result = new VectorSearchProvider.VectorSearchResult(
                "data-structure",
                List.of(
                        new VectorSearchProvider.VectorChunk(
                                "conflicting-owner-vector",
                                "url",
                                "u1:source",
                                "HTTP private vector with conflicting owner metadata",
                                0.99,
                                Map.of("retrieval_runtime", "pgvector", "notebook_id", "data-structure", "user_id", "u2")
                        ),
                        new VectorSearchProvider.VectorChunk(
                                "source-owned-by-other-vector",
                                "url",
                                "u2:source",
                                "HTTP private vector whose source owner conflicts with metadata",
                                0.98,
                                Map.of("retrieval_runtime", "pgvector", "notebook_id", "data-structure", "user_id", "u1")
                        )
                ),
                Map.of("provider", "ai-worker-pgvector")
        );

        var context = service.getRetrievalContext("data-structure", "u1", "HTTP", 5);

        assertThat(context.chunks()).hasSize(1);
        assertThat(context.chunks().getFirst().id()).isEqualTo("fallback");
        assertThat(context.metadata())
                .containsEntry("provider", "knowledge-service-local")
                .containsEntry("retrieval_runtime", "kb_chunk_text");
    }

    @Test
    void retrievalContextFallsBackWhenPgvectorOnlyReturnsInvisibleChunks() {
        chunkRepository.add(new KnowledgeChunk("fallback", "data-structure", "notebook", "doc-1", "HTTP fallback", 0.9, Map.of()));
        vectorSearchProvider.result = new VectorSearchProvider.VectorSearchResult(
                "data-structure",
                List.of(new VectorSearchProvider.VectorChunk(
                        "other-user-vector",
                        "url",
                        "u2:source",
                        "HTTP private vector from another user",
                        0.99,
                        Map.of("retrieval_runtime", "pgvector", "notebook_id", "data-structure", "user_id", "u2")
                )),
                Map.of("provider", "ai-worker-pgvector")
        );

        var context = service.getRetrievalContext("data-structure", "u1", "HTTP", 5);

        assertThat(context.chunks()).hasSize(1);
        assertThat(context.chunks().getFirst().id()).isEqualTo("fallback");
        assertThat(context.metadata())
                .containsEntry("provider", "knowledge-service-local")
                .containsEntry("retrieval_runtime", "kb_chunk_text")
                .containsEntry("chunk_count", 1);
    }

    @Test
    void retrievalContextRejectsAiWorkerKeywordFallbackAsVectorRuntime() {
        chunkRepository.add(new KnowledgeChunk("fallback", "data-structure", "notebook", "doc-1", "HTTP fallback", 0.9, Map.of()));
        vectorSearchProvider.result = new VectorSearchProvider.VectorSearchResult(
                "data-structure",
                List.of(new VectorSearchProvider.VectorChunk(
                        "keyword-fallback-vector",
                        "notebook",
                        "doc-1",
                        "HTTP keyword fallback from the Python vector runtime",
                        0.99,
                        Map.of("retrieval_runtime", "keyword_fallback", "notebook_id", "data-structure")
                )),
                Map.of("provider", "ai-worker-pgvector")
        );

        var context = service.getRetrievalContext("data-structure", "u1", "HTTP", 5);

        assertThat(context.chunks()).hasSize(1);
        assertThat(context.chunks().getFirst().id()).isEqualTo("fallback");
        assertThat(context.metadata())
                .containsEntry("provider", "knowledge-service-local")
                .containsEntry("retrieval_runtime", "kb_chunk_text");
    }

    @Test
    void retrievalContextCanDisableLocalTextFallbackForPgvectorOnlyRuntime() {
        service = new KnowledgeApplicationService(
                notebookRepository,
                chunkRepository,
                urlTextFetcher,
                pdfTextExtractor,
                vectorSearchProvider,
                new KnowledgeRetrievalProperties(false)
        );
        chunkRepository.add(new KnowledgeChunk("fallback", "data-structure", "notebook", "doc-1", "HTTP fallback", 0.9, Map.of()));
        vectorSearchProvider.result = new VectorSearchProvider.VectorSearchResult(
                "data-structure",
                List.of(new VectorSearchProvider.VectorChunk(
                        "other-user-vector",
                        "url",
                        "u2:source",
                        "HTTP private vector from another user",
                        0.99,
                        Map.of("retrieval_runtime", "pgvector", "notebook_id", "data-structure", "user_id", "u2")
                )),
                Map.of("provider", "ai-worker-pgvector")
        );

        var context = service.getRetrievalContext("data-structure", "u1", "HTTP", 5);

        assertThat(context.chunks()).isEmpty();
        assertThat(context.metadata())
                .containsEntry("provider", "ai-worker-pgvector")
                .containsEntry("retrieval_runtime", "pgvector")
                .containsEntry("chunk_count", 0)
                .containsEntry("local_text_fallback_enabled", false)
                .containsEntry("fallback_disabled", true)
                .containsEntry("vector_candidate_count", 1);
    }

    @Test
    void urlIngestFetchesAndIndexesChunksForVisibleNotebook() {
        String url = "https://example.com/http";
        urlTextFetcher.put(url, "HTTP 资料", "HTTP 是应用层协议，负责请求和响应。这个页面包含足够长的正文，能够被知识库切分并写入 kb_chunk，供后续 notebook-only 检索使用。");

        var result = service.ingestUrls("u1", "data-structure", List.of(url));
        var context = service.getRetrievalContext("data-structure", "u1", "应用层", 5);
        var status = service.getKnowledgeStatus("u1", "data-structure");

        assertThat(result.totalUrls()).isEqualTo(1);
        assertThat(result.successfulUrls()).isEqualTo(1);
        assertThat(result.totalChunks()).isEqualTo(1);
        assertThat(result.mappedChunks()).isZero();
        assertThat(result.unmappedChunks()).isEqualTo(1);
        assertThat(result.subjectId()).isEqualTo("data-structure");
        assertThat(context.chunks()).hasSize(1);
        assertThat(context.chunks().getFirst().sourceType()).isEqualTo("url");
        assertThat(context.chunks().getFirst().sourceId()).startsWith("u1:");
        assertThat(context.chunks().getFirst().metadata())
                .containsEntry("doc_type", "url")
                .containsEntry("source_id", url)
                .containsEntry("subject_id", "data-structure")
                .containsEntry("notebook_id", "data-structure")
                .containsEntry("user_id", "u1")
                .containsEntry("embedding_status", Contracts.EmbeddingChunkStatuses.PENDING);
        assertThat(status.docCount()).isEqualTo(1);
        assertThat(status.sharedDocCount()).isZero();
        assertThat(status.personalDocCount()).isEqualTo(1);
        assertThat(status.urlCount()).isEqualTo(1);
        assertThat(status.pdfCount()).isZero();
        assertThat(status.personalUrlCount()).isEqualTo(1);
        assertThat(status.personalPdfCount()).isZero();
        assertThat(status.personalReady()).isFalse();
        assertThat(status.coverageScore()).isEqualTo(0.25d);
        assertThat(status.missingDocTypes()).containsExactly("pdf");
        assertThat(status.suggestedActions()).containsExactly("upload_pdf");
        assertThat(status.retrievalReady()).isTrue();
        assertThat(status.embeddingReady()).isFalse();
    }

    @Test
    void urlIngestReplacesChunksForDuplicateSource() {
        String url = "https://example.com/http";
        urlTextFetcher.put(url, "旧版", "旧版 HTTP 内容足够长，可以被索引进知识库，但第二次导入同一个 URL 时应被替换，避免重复 chunk 堆积。");
        service.ingestUrls("u1", "data-structure", List.of(url));

        urlTextFetcher.put(url, "新版", "新版 HTTP 内容足够长，可以被索引进知识库。第二次导入应替换旧内容，并且 retrieval 只能返回新版内容。");
        service.ingestUrls("u1", "data-structure", List.of(url));

        assertThat(chunkRepository.countByNotebookId("data-structure")).isEqualTo(1);
        assertThat(service.getRetrievalContext("data-structure", "u1", "新版", 5).chunks()).hasSize(1);
        assertThat(service.getRetrievalContext("data-structure", "u1", "旧版", 5).chunks()).isEmpty();
    }

    @Test
    void urlIngestRejectsWhenEveryUrlHasInsufficientText() {
        String url = "https://example.com/empty";
        urlTextFetcher.put(url, "empty", "too short");

        assertThatThrownBy(() -> service.ingestUrls("u1", "data-structure", List.of(url)))
                .isInstanceOf(KnowledgeApplicationException.class)
                .hasMessageContaining("所有 URL 解析失败或内容过少");
    }

    @Test
    void personalChunksAreOnlyReturnedForOwningUser() {
        String url = "https://example.com/private";
        urlTextFetcher.put(url, "个人资料", "个人上传的 HTTP 私有资料足够长，可以写入知识库，但不应该出现在其他用户的检索上下文中，需要保持用户隔离。");
        service.ingestUrls("u1", "data-structure", List.of(url));

        assertThat(service.getRetrievalContext("data-structure", "u1", "私有资料", 5).chunks()).hasSize(1);
        assertThat(service.getRetrievalContext("data-structure", "u2", "私有资料", 5).chunks()).isEmpty();
        assertThat(service.getRetrievalContext("data-structure", "私有资料", 5).chunks()).isEmpty();
        assertThat(service.getKnowledgeStatus("u2", "data-structure").docCount()).isZero();
        assertThat(service.listNotebooks("u2").stream()
                .filter(notebook -> notebook.id().equals("data-structure"))
                .findFirst())
                .get()
                .extracting(KnowledgeApplicationService.NotebookView::docCount)
                .isEqualTo(0);
    }

    @Test
    void retrievalVisibilityIsAppliedBeforeTopK() {
        for (int index = 0; index < 10; index++) {
            chunkRepository.add(new KnowledgeChunk(
                    "other-user-" + index,
                    "data-structure",
                    "url",
                    "u2:source-" + index,
                    "私有资料 HTTP 命中",
                    1.0,
                    Map.of()
            ));
        }
        chunkRepository.add(new KnowledgeChunk(
                "own-low-score",
                "data-structure",
                "url",
                "u1:source",
                "私有资料 HTTP 命中",
                0.1,
                Map.of()
        ));

        var context = service.getRetrievalContext("data-structure", "u1", "私有资料", 1);

        assertThat(context.chunks()).hasSize(1);
        assertThat(context.chunks().getFirst().id()).isEqualTo("own-low-score");
    }

    @Test
    void embeddingBacklogCanBeMarkedReadyWithoutTouchingBusinessFactsDirectly() {
        String url = "https://example.com/vector";
        urlTextFetcher.put(url, "向量资料", "向量检索资料包含足够长的 HTTP 正文，导入后应先进入 embedding backlog，再由内部接口标记 PGVector vector_id。");
        service.ingestUrls("u1", "data-structure", List.of(url));

        var backlog = service.listPendingEmbeddingChunks("data-structure", 10);
        var ready = service.markEmbeddingReady(
                backlog.chunks().getFirst().id(),
                "vec-http-1",
                "text-embedding-3-small",
                Map.of("collection", "kb_data-structure")
        );
        var status = service.getKnowledgeStatus("u1", "data-structure");

        assertThat(backlog.chunks()).hasSize(1);
        assertThat(ready.vectorId()).isEqualTo("vec-http-1");
        assertThat(ready.embeddingStatus()).isEqualTo(Contracts.EmbeddingChunkStatuses.READY);
        assertThat(ready.metadata())
                .containsEntry("embedding_status", Contracts.EmbeddingChunkStatuses.READY)
                .containsEntry("vector_id", "vec-http-1")
                .containsEntry("collection", "kb_data-structure");
        assertThat(status.embeddingReady()).isTrue();
        assertThat(status.personalReady()).isTrue();
        assertThat(service.listPendingEmbeddingChunks("data-structure", 10).chunks()).isEmpty();
    }

    @Test
    void pdfIngestExtractsAndIndexesPersonalChunks() {
        pdfTextExtractor.setPages(List.of(
                new PdfTextExtractor.PdfPageText(1, "HTTP 是应用层协议。这个 PDF 页面包含足够长的正文，可以写入 kb_chunk 并用于 notebook-only 检索。"),
                new PdfTextExtractor.PdfPageText(2, "too short")
        ));

        var result = service.ingestPdf("u1", "data-structure", "network.pdf", new byte[]{1, 2, 3});
        var context = service.getRetrievalContext("data-structure", "u1", "应用层", 5);

        assertThat(result.filename()).isEqualTo("network.pdf");
        assertThat(result.totalPages()).isEqualTo(2);
        assertThat(result.totalChunks()).isEqualTo(1);
        assertThat(result.mappedChunks()).isZero();
        assertThat(result.unmappedChunks()).isEqualTo(1);
        assertThat(result.subjectId()).isEqualTo("data-structure");
        assertThat(context.chunks()).hasSize(1);
        assertThat(context.chunks().getFirst().sourceType()).isEqualTo("pdf");
        assertThat(context.chunks().getFirst().sourceId()).startsWith("u1:");
        assertThat(context.chunks().getFirst().metadata())
                .containsEntry("doc_type", "pdf")
                .containsEntry("source_id", "network.pdf")
                .containsEntry("page", 1)
                .containsEntry("subject_id", "data-structure")
                .containsEntry("notebook_id", "data-structure")
                .containsEntry("user_id", "u1")
                .containsEntry("embedding_status", Contracts.EmbeddingChunkStatuses.PENDING);
    }

    @Test
    void pdfIngestReplacesChunksForSameFilename() {
        pdfTextExtractor.setPages(List.of(new PdfTextExtractor.PdfPageText(1, "旧版 PDF 内容足够长，可以写入知识库，但同名文件再次上传时应被新版内容替换，避免重复资料污染检索结果。")));
        service.ingestPdf("u1", "data-structure", "network.pdf", new byte[]{1});

        pdfTextExtractor.setPages(List.of(new PdfTextExtractor.PdfPageText(1, "新版 PDF 内容足够长，可以写入知识库，并且旧版同名文件内容不应继续出现在检索结果里，确保替换逻辑生效。")));
        service.ingestPdf("u1", "data-structure", "network.pdf", new byte[]{2});

        assertThat(chunkRepository.countByNotebookId("data-structure")).isEqualTo(1);
        assertThat(service.getRetrievalContext("data-structure", "u1", "新版", 5).chunks()).hasSize(1);
        assertThat(service.getRetrievalContext("data-structure", "u1", "重复资料污染", 5).chunks()).isEmpty();
    }

    @Test
    void pdfIngestRejectsNonPdfFilename() {
        assertThatThrownBy(() -> service.ingestPdf("u1", "data-structure", "network.txt", new byte[]{1}))
                .isInstanceOf(KnowledgeApplicationException.class)
                .hasMessageContaining("仅支持 PDF 文件上传");
    }

    private static final class InMemoryNotebookRepository implements KnowledgeNotebookRepository {
        private final Map<String, KnowledgeNotebook> notebooks = new LinkedHashMap<>();

        @Override
        public List<KnowledgeNotebook> listVisibleToUser(String userId) {
            return notebooks.values().stream()
                    .filter(notebook -> notebook.systemDefault() || notebook.ownerUserId().equals(userId))
                    .toList();
        }

        @Override
        public Optional<KnowledgeNotebook> findVisibleToUser(String userId, String notebookId) {
            return Optional.ofNullable(notebooks.get(notebookId))
                    .filter(notebook -> notebook.systemDefault() || notebook.ownerUserId().equals(userId));
        }

        @Override
        public KnowledgeNotebook save(KnowledgeNotebook notebook) {
            Instant now = Instant.now();
            KnowledgeNotebook saved = new KnowledgeNotebook(
                    notebook.id(),
                    notebook.ownerUserId(),
                    notebook.name(),
                    notebook.icon(),
                    notebook.description(),
                    notebook.systemDefault(),
                    notebook.createdAt() == null ? now : notebook.createdAt(),
                    now
            );
            notebooks.put(saved.id(), saved);
            return saved;
        }

        @Override
        public void delete(String notebookId) {
            notebooks.remove(notebookId);
        }
    }

    private static final class InMemoryChunkRepository implements KnowledgeChunkRepository {
        private final List<KnowledgeChunk> chunks = new ArrayList<>();

        void add(KnowledgeChunk chunk) {
            chunks.add(chunk);
        }

        @Override
        public long countByNotebookId(String notebookId) {
            return chunks.stream().filter(chunk -> chunk.notebookId().equals(notebookId)).count();
        }

        @Override
        public long countSystemChunksByNotebookId(String notebookId) {
            return chunks.stream()
                    .filter(chunk -> chunk.notebookId().equals(notebookId))
                    .filter(chunk -> chunk.sourceType().equals("notebook"))
                    .count();
        }

        @Override
        public long countPersonalChunksByNotebookIdAndUserId(String notebookId, String userId) {
            return chunks.stream()
                    .filter(chunk -> chunk.notebookId().equals(notebookId))
                    .filter(chunk -> !chunk.sourceType().equals("notebook"))
                    .filter(chunk -> chunk.sourceId().startsWith(userId + ":"))
                    .count();
        }

        @Override
        public long countEmbeddingReadyVisibleChunks(String notebookId, String userId) {
            return chunks.stream()
                    .filter(chunk -> chunk.notebookId().equals(notebookId))
                    .filter(chunk -> chunk.sourceType().equals("notebook") || chunk.sourceId().startsWith(userId + ":"))
                    .filter(chunk -> chunk.embeddingStatus().equals(Contracts.EmbeddingChunkStatuses.READY))
                    .count();
        }

        @Override
        public long countVisibleChunksBySourceType(String notebookId, String userId, String sourceType) {
            return chunks.stream()
                    .filter(chunk -> chunk.notebookId().equals(notebookId))
                    .filter(chunk -> chunk.sourceType().equals(sourceType))
                    .filter(chunk -> chunk.sourceType().equals("notebook") || chunk.sourceId().startsWith(userId + ":"))
                    .count();
        }

        @Override
        public long countEmbeddingReadyVisibleChunksBySourceType(String notebookId, String userId, String sourceType) {
            return chunks.stream()
                    .filter(chunk -> chunk.notebookId().equals(notebookId))
                    .filter(chunk -> chunk.sourceType().equals(sourceType))
                    .filter(chunk -> chunk.sourceType().equals("notebook") || chunk.sourceId().startsWith(userId + ":"))
                    .filter(chunk -> chunk.embeddingStatus().equals(Contracts.EmbeddingChunkStatuses.READY))
                    .count();
        }

        @Override
        public List<KnowledgeChunk> searchVisible(String notebookId, String userId, String query, int topK) {
            String normalizedQuery = String.valueOf(query == null ? "" : query).toLowerCase();
            String userPrefix = String.valueOf(userId == null ? "" : userId).trim() + ":";
            return chunks.stream()
                    .filter(chunk -> chunk.notebookId().equals(notebookId))
                    .filter(chunk -> chunk.sourceType().equals("notebook") || chunk.sourceId().startsWith(userPrefix))
                    .filter(chunk -> normalizedQuery.isBlank() || chunk.text().toLowerCase().contains(normalizedQuery))
                    .sorted(Comparator.comparingDouble(KnowledgeChunk::score).reversed().thenComparing(KnowledgeChunk::id))
                    .limit(topK)
                    .toList();
        }

        @Override
        public List<KnowledgeChunk> listPendingEmbeddingChunks(String notebookId, int limit) {
            String normalizedNotebookId = String.valueOf(notebookId == null ? "" : notebookId).trim();
            return chunks.stream()
                    .filter(chunk -> normalizedNotebookId.isBlank() || chunk.notebookId().equals(normalizedNotebookId))
                    .filter(chunk -> !chunk.embeddingStatus().equals(Contracts.EmbeddingChunkStatuses.READY))
                    .sorted(Comparator.comparing(KnowledgeChunk::id))
                    .limit(limit)
                    .toList();
        }

        @Override
        public void replaceSourceChunks(String notebookId, String sourceType, String sourceId, List<KnowledgeChunk> replacementChunks) {
            chunks.removeIf(chunk -> chunk.notebookId().equals(notebookId)
                    && chunk.sourceType().equals(sourceType)
                    && chunk.sourceId().equals(sourceId));
            chunks.addAll(replacementChunks);
        }

        @Override
        public Optional<KnowledgeChunk> markEmbeddingReady(
                String chunkId,
                String vectorId,
                String embeddingModel,
                Map<String, Object> metadata
        ) {
            for (int index = 0; index < chunks.size(); index++) {
                KnowledgeChunk chunk = chunks.get(index);
                if (!chunk.id().equals(chunkId)) {
                    continue;
                }
                Map<String, Object> updatedMetadata = new LinkedHashMap<>(chunk.metadata());
                updatedMetadata.putAll(metadata == null ? Map.of() : metadata);
                updatedMetadata.put("vector_id", vectorId);
                updatedMetadata.put("embedding_status", Contracts.EmbeddingChunkStatuses.READY);
                updatedMetadata.put("embedding_model", embeddingModel);
                KnowledgeChunk updated = new KnowledgeChunk(
                        chunk.id(),
                        chunk.notebookId(),
                        chunk.sourceType(),
                        chunk.sourceId(),
                        vectorId,
                        Contracts.EmbeddingChunkStatuses.READY,
                        embeddingModel,
                        Instant.now(),
                        chunk.text(),
                        chunk.score(),
                        updatedMetadata
                );
                chunks.set(index, updated);
                return Optional.of(updated);
            }
            return Optional.empty();
        }
    }

    private static final class FakeUrlTextFetcher implements UrlTextFetcher {
        private final Map<String, UrlTextFetcher.FetchedUrlText> responses = new LinkedHashMap<>();

        void put(String url, String title, String text) {
            responses.put(url, new UrlTextFetcher.FetchedUrlText(url, title, text));
        }

        @Override
        public UrlTextFetcher.FetchedUrlText fetch(String url) {
            return responses.getOrDefault(url, new UrlTextFetcher.FetchedUrlText(url, "", ""));
        }
    }

    private static final class FakePdfTextExtractor implements PdfTextExtractor {
        private List<PdfTextExtractor.PdfPageText> pages = List.of();

        void setPages(List<PdfTextExtractor.PdfPageText> pages) {
            this.pages = pages;
        }

        @Override
        public List<PdfTextExtractor.PdfPageText> extract(byte[] content) {
            return pages;
        }
    }

    private static final class FakeVectorSearchProvider implements VectorSearchProvider {
        private final List<String> requests = new ArrayList<>();
        private VectorSearchResult result = VectorSearchResult.empty("data-structure");

        @Override
        public VectorSearchResult search(String notebookId, String userId, String query, int topK) {
            requests.add(notebookId + "|" + userId + "|" + query + "|" + topK);
            return result;
        }

        List<String> requests() {
            return requests;
        }
    }
}
