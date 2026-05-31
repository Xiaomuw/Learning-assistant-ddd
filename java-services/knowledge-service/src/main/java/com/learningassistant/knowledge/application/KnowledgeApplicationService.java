package com.learningassistant.knowledge.application;

import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.knowledge.domain.KnowledgeChunk;
import com.learningassistant.knowledge.domain.KnowledgeChunkRepository;
import com.learningassistant.knowledge.domain.KnowledgeNotebook;
import com.learningassistant.knowledge.domain.KnowledgeNotebookRepository;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KnowledgeApplicationService {
    private static final String DEFAULT_ICON = "📚";
    private static final int MAX_URLS_PER_REQUEST = 20;
    private static final int MAX_URL_LENGTH = 512;
    private static final int MIN_URL_TEXT_LENGTH = 50;
    private static final int CHUNK_SIZE = 1200;
    private static final int CHUNK_OVERLAP = 120;

    private final KnowledgeNotebookRepository notebookRepository;
    private final KnowledgeChunkRepository chunkRepository;
    private final UrlTextFetcher urlTextFetcher;
    private final PdfTextExtractor pdfTextExtractor;
    private final VectorSearchProvider vectorSearchProvider;
    private final KnowledgeRetrievalProperties retrievalProperties;

    public KnowledgeApplicationService(
            KnowledgeNotebookRepository notebookRepository,
            KnowledgeChunkRepository chunkRepository,
            UrlTextFetcher urlTextFetcher,
            PdfTextExtractor pdfTextExtractor,
            VectorSearchProvider vectorSearchProvider,
            KnowledgeRetrievalProperties retrievalProperties
    ) {
        this.notebookRepository = notebookRepository;
        this.chunkRepository = chunkRepository;
        this.urlTextFetcher = urlTextFetcher;
        this.pdfTextExtractor = pdfTextExtractor;
        this.vectorSearchProvider = vectorSearchProvider;
        this.retrievalProperties = retrievalProperties;
    }

    @Transactional(readOnly = true)
    public List<NotebookView> listNotebooks(String userId) {
        String normalizedUserId = normalizeUserId(userId);
        return notebookRepository.listVisibleToUser(normalizedUserId).stream()
                .map(notebook -> toView(notebook, normalizedUserId))
                .toList();
    }

    @Transactional(readOnly = true)
    public NotebookView getNotebook(String userId, String notebookId) {
        String normalizedUserId = normalizeUserId(userId);
        return toView(loadVisibleNotebook(normalizedUserId, notebookId), normalizedUserId);
    }

    @Transactional
    public NotebookView createNotebook(String userId, String name, String icon, String description) {
        String normalizedUserId = normalizeUserId(userId);
        String notebookName = normalizeName(name);
        KnowledgeNotebook notebook = new KnowledgeNotebook(
                "nb_" + UUID.randomUUID().toString().replace("-", ""),
                normalizedUserId,
                notebookName,
                normalizeIcon(icon),
                normalizeDescription(description),
                false,
                null,
                null
        );
        return toView(notebookRepository.save(notebook), normalizedUserId);
    }

    @Transactional
    public NotebookView updateNotebook(String userId, String notebookId, String name, String icon, String description) {
        KnowledgeNotebook existing = loadVisibleNotebook(userId, notebookId);
        if (existing.systemDefault()) {
            throw KnowledgeApplicationException.forbidden("系统默认 notebook 不能修改");
        }
        KnowledgeNotebook updated = new KnowledgeNotebook(
                existing.id(),
                existing.ownerUserId(),
                normalizeName(name),
                normalizeIcon(icon),
                normalizeDescription(description),
                existing.systemDefault(),
                existing.createdAt(),
                Instant.now()
        );
        return toView(notebookRepository.save(updated), normalizeUserId(userId));
    }

    @Transactional
    public DeleteNotebookResult deleteNotebook(String userId, String notebookId) {
        KnowledgeNotebook existing = loadVisibleNotebook(userId, notebookId);
        if (existing.systemDefault()) {
            throw KnowledgeApplicationException.forbidden("系统默认 notebook 不能删除");
        }
        notebookRepository.delete(existing.id());
        return new DeleteNotebookResult("已删除 notebook");
    }

    @Transactional(readOnly = true)
    public NotebookKnowledgeStatus getKnowledgeStatus(String userId, String notebookId) {
        String normalizedUserId = normalizeUserId(userId);
        KnowledgeNotebook notebook = loadVisibleNotebook(normalizedUserId, notebookId);
        long sharedDocCount = chunkRepository.countSystemChunksByNotebookId(notebook.id());
        long personalDocCount = chunkRepository.countPersonalChunksByNotebookIdAndUserId(notebook.id(), normalizedUserId);
        long docCount = sharedDocCount + personalDocCount;
        long embeddingReadyCount = chunkRepository.countEmbeddingReadyVisibleChunks(notebook.id(), normalizedUserId);
        long urlCount = chunkRepository.countVisibleChunksBySourceType(notebook.id(), normalizedUserId, "url");
        long pdfCount = chunkRepository.countVisibleChunksBySourceType(notebook.id(), normalizedUserId, "pdf");
        long personalReadyCount = chunkRepository.countEmbeddingReadyVisibleChunksBySourceType(notebook.id(), normalizedUserId, "url")
                + chunkRepository.countEmbeddingReadyVisibleChunksBySourceType(notebook.id(), normalizedUserId, "pdf");
        String coverageLevel = coverageLevel(docCount);
        return new NotebookKnowledgeStatus(
                notebook.id(),
                "kb_" + notebook.id(),
                docCount,
                sharedDocCount,
                personalDocCount,
                0,
                0,
                0,
                urlCount,
                pdfCount,
                pdfCount,
                urlCount,
                personalDocCount > 0 && personalReadyCount == personalDocCount,
                docCount > 0 && embeddingReadyCount == docCount,
                docCount > 0,
                coverageLevel,
                coverageScore(coverageLevel),
                missingDocTypes(urlCount, pdfCount),
                suggestedKnowledgeActions(urlCount, pdfCount)
        );
    }

    @Transactional(readOnly = true)
    public NotebookKnowledgeGenerationResult generateNotebookKnowledgeBase(String userId, String notebookId) {
        String normalizedUserId = normalizeUserId(userId);
        loadVisibleNotebook(normalizedUserId, notebookId);
        throw KnowledgeApplicationException.forbidden("默认知识库由系统维护，暂不支持用户手动生成知识框架");
    }

    @Transactional(readOnly = true)
    public RetrievalContext getRetrievalContext(String notebookId, String query, int topK) {
        return getRetrievalContext(notebookId, "", query, topK);
    }

    @Transactional(readOnly = true)
    public RetrievalContext getRetrievalContext(String notebookId, String userId, String query, int topK) {
        int boundedTopK = Math.max(1, Math.min(topK <= 0 ? 5 : topK, 20));
        String normalizedNotebookId = normalizeNotebookId(notebookId);
        String normalizedUserId = String.valueOf(userId == null ? "" : userId).trim();
        VectorSearchProvider.VectorSearchResult vectorSearchResult = vectorSearchProvider.search(
                        normalizedNotebookId,
                        normalizedUserId,
                        String.valueOf(query == null ? "" : query).trim(),
                        boundedTopK
                );
        List<EvidenceChunkView> vectorChunks = vectorSearchResult
                .chunks()
                .stream()
                .filter(chunk -> !chunk.id().isBlank() && !chunk.text().isBlank())
                .filter(this::isPgvectorRuntimeChunk)
                .filter(chunk -> isVisibleVectorChunk(chunk, normalizedNotebookId, normalizedUserId))
                .limit(boundedTopK)
                .map(this::toEvidenceChunkView)
                .toList();
        if (!vectorChunks.isEmpty()) {
            return new RetrievalContext(normalizedNotebookId, vectorChunks, retrievalMetadata(
                    vectorSearchResult.metadata(),
                    "ai-worker-pgvector",
                    "pgvector",
                    vectorChunks.size()
            ));
        }
        if (!retrievalProperties.localTextFallbackEnabled()) {
            return new RetrievalContext(normalizedNotebookId, List.of(), retrievalMetadata(
                    vectorSearchResult.metadata(),
                    "ai-worker-pgvector",
                    "pgvector",
                    0,
                    Map.of(
                            "local_text_fallback_enabled", false,
                            "fallback_disabled", true,
                            "vector_candidate_count", vectorSearchResult.chunks().size()
                    )
            ));
        }
        List<EvidenceChunkView> chunks = chunkRepository.searchVisible(
                        normalizedNotebookId,
                        normalizedUserId,
                        String.valueOf(query == null ? "" : query).trim(),
                        boundedTopK
                )
                .stream()
                .map(this::toEvidenceChunkView)
                .toList();
        return new RetrievalContext(normalizedNotebookId, chunks, retrievalMetadata(
                Map.of(),
                "knowledge-service-local",
                "kb_chunk_text",
                chunks.size()
        ));
    }

    @Transactional(readOnly = true)
    public EmbeddingBacklog listPendingEmbeddingChunks(String notebookId, int limit) {
        int boundedLimit = Math.max(1, Math.min(limit <= 0 ? 100 : limit, 500));
        List<EmbeddingChunkView> chunks = chunkRepository.listPendingEmbeddingChunks(normalizeOptionalNotebookId(notebookId), boundedLimit)
                .stream()
                .map(this::toEmbeddingChunkView)
                .toList();
        return new EmbeddingBacklog(chunks);
    }

    @Transactional
    public EmbeddingChunkView markEmbeddingReady(
            String chunkId,
            String vectorId,
            String embeddingModel,
            Map<String, Object> metadata
    ) {
        String normalizedChunkId = String.valueOf(chunkId == null ? "" : chunkId).trim();
        if (normalizedChunkId.isBlank()) {
            throw KnowledgeApplicationException.validation("缺少 chunk_id");
        }
        String normalizedVectorId = String.valueOf(vectorId == null ? "" : vectorId).trim();
        if (normalizedVectorId.isBlank()) {
            throw KnowledgeApplicationException.validation("缺少 vector_id");
        }
        return chunkRepository.markEmbeddingReady(
                        normalizedChunkId,
                        normalizedVectorId,
                        String.valueOf(embeddingModel == null ? "" : embeddingModel).trim(),
                        metadata == null ? Map.of() : metadata
                )
                .map(this::toEmbeddingChunkView)
                .orElseThrow(() -> KnowledgeApplicationException.notFound("chunk 不存在"));
    }

    public UrlIngestResult ingestUrls(String userId, String notebookId, List<String> urls) {
        String normalizedUserId = normalizeUserId(userId);
        KnowledgeNotebook notebook = loadVisibleNotebook(normalizedUserId, notebookId);
        List<String> normalizedUrls = normalizeUrls(urls);
        int successfulUrls = 0;
        int totalChunks = 0;
        for (String url : normalizedUrls) {
            UrlTextFetcher.FetchedUrlText fetched = urlTextFetcher.fetch(url);
            String text = normalizeWhitespace(fetched == null ? "" : fetched.text());
            if (text.length() < MIN_URL_TEXT_LENGTH) {
                continue;
            }
            String sourceId = personalSourceId(normalizedUserId, url);
            List<KnowledgeChunk> chunks = chunkUrlText(notebook.id(), normalizedUserId, sourceId, url, fetched.title(), text);
            chunkRepository.replaceSourceChunks(notebook.id(), "url", sourceId, chunks);
            successfulUrls++;
            totalChunks += chunks.size();
        }
        if (totalChunks == 0) {
            throw KnowledgeApplicationException.validation("所有 URL 解析失败或内容过少");
        }
        return new UrlIngestResult(
                normalizedUrls.size(),
                successfulUrls,
                totalChunks,
                0,
                totalChunks,
                notebook.id(),
                "成功抓取 " + successfulUrls + "/" + normalizedUrls.size() + " 个网页"
        );
    }

    public PdfIngestResult ingestPdf(String userId, String notebookId, String filename, byte[] content) {
        String normalizedUserId = normalizeUserId(userId);
        KnowledgeNotebook notebook = loadVisibleNotebook(normalizedUserId, notebookId);
        String normalizedFilename = normalizePdfFilename(filename);
        if (content == null || content.length == 0) {
            throw KnowledgeApplicationException.validation("上传文件为空");
        }
        List<PdfTextExtractor.PdfPageText> pages = pdfTextExtractor.extract(content);
        String sourceId = personalSourceId(normalizedUserId, normalizedFilename);
        List<KnowledgeChunk> chunks = chunkPdfPages(notebook.id(), normalizedUserId, sourceId, normalizedFilename, pages);
        if (chunks.isEmpty()) {
            throw KnowledgeApplicationException.validation("PDF 解析失败或内容为空");
        }
        chunkRepository.replaceSourceChunks(notebook.id(), "pdf", sourceId, chunks);
        return new PdfIngestResult(
                normalizedFilename,
                pages.size(),
                chunks.size(),
                0,
                chunks.size(),
                notebook.id(),
                "上传并入库成功（学科: " + notebook.id() + "）"
        );
    }

    private KnowledgeNotebook loadVisibleNotebook(String userId, String notebookId) {
        return notebookRepository.findVisibleToUser(normalizeUserId(userId), normalizeNotebookId(notebookId))
                .orElseThrow(() -> KnowledgeApplicationException.notFound("notebook 不存在"));
    }

    private NotebookView toView(KnowledgeNotebook notebook, String userId) {
        return new NotebookView(
                notebook.id(),
                notebook.name(),
                notebook.icon(),
                notebook.description(),
                (int) Math.min(Integer.MAX_VALUE, countVisibleChunks(notebook.id(), userId)),
                notebook.createdAt()
        );
    }

    private long countVisibleChunks(String notebookId, String userId) {
        return chunkRepository.countSystemChunksByNotebookId(notebookId)
                + chunkRepository.countPersonalChunksByNotebookIdAndUserId(notebookId, userId);
    }

    private EvidenceChunkView toEvidenceChunkView(KnowledgeChunk chunk) {
        return new EvidenceChunkView(
                chunk.id(),
                chunk.sourceType(),
                chunk.sourceId(),
                chunk.text(),
                chunk.score(),
                chunk.metadata()
        );
    }

    private EvidenceChunkView toEvidenceChunkView(VectorSearchProvider.VectorChunk chunk) {
        return new EvidenceChunkView(
                chunk.id(),
                chunk.sourceType(),
                chunk.sourceId(),
                chunk.text(),
                chunk.score(),
                chunk.metadata()
        );
    }

    private boolean isVisibleVectorChunk(VectorSearchProvider.VectorChunk chunk, String notebookId, String userId) {
        if (!belongsToNotebook(chunk, notebookId)) {
            return false;
        }
        String normalizedUserId = String.valueOf(userId == null ? "" : userId).trim();
        String metadataUserId = String.valueOf(chunk.metadata().getOrDefault("user_id", "")).trim();
        String visibility = String.valueOf(chunk.metadata().getOrDefault("visibility", "")).trim().toLowerCase(Locale.ROOT);
        String sourceOwnerId = requiresPersonalOwner(chunk.sourceType()) ? sourceOwnerId(chunk.sourceId()) : "";
        if (!metadataUserId.isBlank()) {
            if (!sourceOwnerId.isBlank() && !sourceOwnerId.equals(metadataUserId)) {
                return false;
            }
            return normalizedUserId.equals(metadataUserId);
        }
        if (!sourceOwnerId.isBlank()) {
            return normalizedUserId.equals(sourceOwnerId);
        }
        if ("personal".equals(visibility)) {
            return false;
        }
        return !requiresPersonalOwner(chunk.sourceType());
    }

    private boolean requiresPersonalOwner(String sourceType) {
        return switch (String.valueOf(sourceType == null ? "" : sourceType).trim().toLowerCase(Locale.ROOT)) {
            case "url", "pdf" -> true;
            default -> false;
        };
    }

    private String sourceOwnerId(String sourceId) {
        String normalized = String.valueOf(sourceId == null ? "" : sourceId).trim();
        if (normalized.contains("://")) {
            return "";
        }
        int separator = normalized.indexOf(':');
        if (separator <= 0) {
            return "";
        }
        return normalized.substring(0, separator).trim();
    }

    private boolean isPgvectorRuntimeChunk(VectorSearchProvider.VectorChunk chunk) {
        Object runtime = chunk.metadata().get("retrieval_runtime");
        return "pgvector".equalsIgnoreCase(String.valueOf(runtime == null ? "" : runtime).trim());
    }

    private boolean belongsToNotebook(VectorSearchProvider.VectorChunk chunk, String notebookId) {
        String expectedNotebookId = String.valueOf(notebookId == null ? "" : notebookId).trim();
        if (expectedNotebookId.isBlank()) {
            return false;
        }
        Object metadataNotebookId = chunk.metadata().get("notebook_id");
        Object metadataSubjectId = chunk.metadata().get("subject_id");
        String resultNotebookId = String.valueOf(metadataNotebookId == null ? "" : metadataNotebookId).trim();
        String resultSubjectId = String.valueOf(metadataSubjectId == null ? "" : metadataSubjectId).trim();
        if (resultNotebookId.isBlank() && resultSubjectId.isBlank()) {
            return false;
        }
        return (resultNotebookId.isBlank() || resultNotebookId.equals(expectedNotebookId))
                && (resultSubjectId.isBlank() || resultSubjectId.equals(expectedNotebookId));
    }

    private EmbeddingChunkView toEmbeddingChunkView(KnowledgeChunk chunk) {
        return new EmbeddingChunkView(
                chunk.id(),
                chunk.notebookId(),
                chunk.sourceType(),
                chunk.sourceId(),
                chunk.vectorId(),
                chunk.embeddingStatus(),
                chunk.embeddingModel(),
                chunk.embeddedAt(),
                chunk.text(),
                chunk.metadata()
        );
    }

    private String normalizeUserId(String userId) {
        String normalized = String.valueOf(userId == null ? "" : userId).trim();
        if (normalized.isBlank()) {
            throw KnowledgeApplicationException.validation("缺少认证用户");
        }
        return normalized;
    }

    private String normalizeNotebookId(String notebookId) {
        String normalized = String.valueOf(notebookId == null ? "" : notebookId).trim();
        if (normalized.isBlank()) {
            throw KnowledgeApplicationException.validation("缺少 notebook_id");
        }
        return normalized;
    }

    private String normalizeOptionalNotebookId(String notebookId) {
        return String.valueOf(notebookId == null ? "" : notebookId).trim();
    }

    private String normalizeName(String name) {
        String normalized = String.valueOf(name == null ? "" : name).trim();
        if (normalized.isBlank()) {
            throw KnowledgeApplicationException.validation("notebook 名称不能为空");
        }
        if (normalized.length() > 120) {
            throw KnowledgeApplicationException.validation("notebook 名称不能超过 120 个字符");
        }
        return normalized;
    }

    private String normalizeIcon(String icon) {
        String normalized = String.valueOf(icon == null ? "" : icon).trim();
        return normalized.isBlank() ? DEFAULT_ICON : normalized;
    }

    private String normalizeDescription(String description) {
        String normalized = String.valueOf(description == null ? "" : description).trim();
        return normalized.length() > 1000 ? normalized.substring(0, 1000) : normalized;
    }

    private String coverageLevel(long docCount) {
        if (docCount <= 0) {
            return Contracts.NotebookKnowledgeCoverageLevels.EMPTY;
        }
        if (docCount < 5) {
            return Contracts.NotebookKnowledgeCoverageLevels.SPARSE;
        }
        if (docCount < 20) {
            return Contracts.NotebookKnowledgeCoverageLevels.PARTIAL;
        }
        return Contracts.NotebookKnowledgeCoverageLevels.READY;
    }

    private double coverageScore(String coverageLevel) {
        return switch (coverageLevel) {
            case Contracts.NotebookKnowledgeCoverageLevels.READY -> 1.0d;
            case Contracts.NotebookKnowledgeCoverageLevels.PARTIAL -> 0.6d;
            case Contracts.NotebookKnowledgeCoverageLevels.SPARSE -> 0.25d;
            default -> 0.0d;
        };
    }

    private List<String> missingDocTypes(long urlCount, long pdfCount) {
        List<String> missing = new ArrayList<>();
        if (pdfCount <= 0) {
            missing.add("pdf");
        }
        if (urlCount <= 0) {
            missing.add("url");
        }
        return List.copyOf(missing);
    }

    private List<String> suggestedKnowledgeActions(long urlCount, long pdfCount) {
        List<String> actions = new ArrayList<>();
        if (pdfCount <= 0) {
            actions.add("upload_pdf");
        }
        if (urlCount <= 0) {
            actions.add("add_url");
        }
        return List.copyOf(actions);
    }

    private List<String> normalizeUrls(List<String> urls) {
        List<String> normalizedUrls = new ArrayList<>();
        for (String rawUrl : urls == null ? List.<String>of() : urls) {
            String normalized = String.valueOf(rawUrl == null ? "" : rawUrl).trim();
            if (normalized.isBlank()) {
                continue;
            }
            if (normalized.length() > MAX_URL_LENGTH) {
                throw KnowledgeApplicationException.validation("URL 不能超过 " + MAX_URL_LENGTH + " 个字符");
            }
            URI uri;
            try {
                uri = URI.create(normalized);
            } catch (IllegalArgumentException exc) {
                throw KnowledgeApplicationException.validation("URL 格式不合法");
            }
            String scheme = String.valueOf(uri.getScheme() == null ? "" : uri.getScheme()).toLowerCase();
            if (!scheme.equals("http") && !scheme.equals("https")) {
                throw KnowledgeApplicationException.validation("仅支持 http/https URL");
            }
            if (String.valueOf(uri.getHost() == null ? "" : uri.getHost()).isBlank()) {
                throw KnowledgeApplicationException.validation("URL 格式不合法");
            }
            if (!normalizedUrls.contains(normalized)) {
                normalizedUrls.add(normalized);
            }
        }
        if (normalizedUrls.isEmpty()) {
            throw KnowledgeApplicationException.validation("请至少提供一个 URL");
        }
        if (normalizedUrls.size() > MAX_URLS_PER_REQUEST) {
            throw KnowledgeApplicationException.validation("单次最多导入 " + MAX_URLS_PER_REQUEST + " 个 URL");
        }
        return normalizedUrls;
    }

    private List<KnowledgeChunk> chunkUrlText(String notebookId, String userId, String sourceId, String url, String title, String text) {
        List<KnowledgeChunk> chunks = new ArrayList<>();
        int cursor = 0;
        int index = 0;
        while (cursor < text.length()) {
            int end = Math.min(text.length(), cursor + CHUNK_SIZE);
            if (end < text.length()) {
                int boundary = Math.max(text.lastIndexOf('\n', end), text.lastIndexOf('。', end));
                if (boundary >= cursor + 400 && boundary < end) {
                    end = boundary + 1;
                }
            }
            String chunkText = text.substring(cursor, end).trim();
            if (!chunkText.isBlank()) {
                chunks.add(new KnowledgeChunk(
                        chunkId(notebookId, sourceId, index, chunkText),
                        notebookId,
                        "url",
                        sourceId,
                        chunkText,
                        1.0d / (index + 1),
                        urlChunkMetadata(notebookId, userId, url, title, index)
                ));
                index++;
            }
            if (end >= text.length()) {
                break;
            }
            cursor = Math.max(end - CHUNK_OVERLAP, cursor + 1);
        }
        return chunks;
    }

    private List<KnowledgeChunk> chunkPdfPages(
            String notebookId,
            String userId,
            String sourceId,
            String filename,
            List<PdfTextExtractor.PdfPageText> pages
    ) {
        List<KnowledgeChunk> chunks = new ArrayList<>();
        for (PdfTextExtractor.PdfPageText page : pages == null ? List.<PdfTextExtractor.PdfPageText>of() : pages) {
            String text = normalizeWhitespace(page.text());
            if (text.length() < MIN_URL_TEXT_LENGTH) {
                continue;
            }
            chunks.addAll(chunkPdfPageText(notebookId, userId, sourceId, filename, page.pageNumber(), text, chunks.size()));
        }
        return chunks;
    }

    private List<KnowledgeChunk> chunkPdfPageText(
            String notebookId,
            String userId,
            String sourceId,
            String filename,
            int pageNumber,
            String text,
            int globalOffset
    ) {
        List<KnowledgeChunk> chunks = new ArrayList<>();
        int cursor = 0;
        int index = 0;
        while (cursor < text.length()) {
            int end = Math.min(text.length(), cursor + CHUNK_SIZE);
            if (end < text.length()) {
                int boundary = Math.max(text.lastIndexOf('\n', end), text.lastIndexOf('。', end));
                if (boundary >= cursor + 400 && boundary < end) {
                    end = boundary + 1;
                }
            }
            String chunkText = text.substring(cursor, end).trim();
            if (!chunkText.isBlank()) {
                chunks.add(new KnowledgeChunk(
                        chunkId(notebookId, sourceId, pageNumber * 10000 + index, chunkText),
                        notebookId,
                        "pdf",
                        sourceId,
                        chunkText,
                        1.0d / (globalOffset + index + 1),
                        pdfChunkMetadata(notebookId, userId, filename, pageNumber, index)
                ));
                index++;
            }
            if (end >= text.length()) {
                break;
            }
            cursor = Math.max(end - CHUNK_OVERLAP, cursor + 1);
        }
        return chunks;
    }

    private Map<String, Object> urlChunkMetadata(String notebookId, String userId, String url, String title, int index) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("subject_id", notebookId);
        metadata.put("notebook_id", notebookId);
        metadata.put("user_id", userId);
        metadata.put("doc_type", "url");
        metadata.put("source", url);
        metadata.put("source_id", url);
        metadata.put("source_file", url);
        metadata.put("chunk_index", index);
        metadata.put("title", String.valueOf(title == null ? "" : title).trim());
        metadata.put("visibility", "personal");
        metadata.put("embedding_status", Contracts.EmbeddingChunkStatuses.PENDING);
        return metadata;
    }

    private Map<String, Object> pdfChunkMetadata(String notebookId, String userId, String filename, int pageNumber, int index) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("subject_id", notebookId);
        metadata.put("notebook_id", notebookId);
        metadata.put("user_id", userId);
        metadata.put("doc_type", "pdf");
        metadata.put("source", filename);
        metadata.put("source_id", filename);
        metadata.put("source_file", filename);
        metadata.put("page", pageNumber);
        metadata.put("chunk_index", index);
        metadata.put("visibility", "personal");
        metadata.put("embedding_status", Contracts.EmbeddingChunkStatuses.PENDING);
        return metadata;
    }

    private Map<String, Object> retrievalMetadata(
            Map<String, Object> metadata,
            String defaultProvider,
            String defaultRuntime,
            int chunkCount
    ) {
        return retrievalMetadata(metadata, defaultProvider, defaultRuntime, chunkCount, Map.of());
    }

    private Map<String, Object> retrievalMetadata(
            Map<String, Object> metadata,
            String defaultProvider,
            String defaultRuntime,
            int chunkCount,
            Map<String, Object> overrides
    ) {
        Map<String, Object> merged = new LinkedHashMap<>(metadata == null ? Map.of() : metadata);
        merged.put("provider", defaultProvider);
        merged.put("retrieval_runtime", defaultRuntime);
        merged.put("chunk_count", chunkCount);
        merged.putAll(overrides == null ? Map.of() : overrides);
        return merged;
    }

    private String chunkId(String notebookId, String url, int index, String text) {
        return "url_" + sha256(notebookId + "\0" + url + "\0" + index + "\0" + text).substring(0, 32);
    }

    private String personalSourceId(String userId, String sourceId) {
        return normalizeUserId(userId) + ":" + sha256(sourceId).substring(0, 32);
    }

    private String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exc) {
            throw new IllegalStateException("SHA-256 is required", exc);
        }
    }

    private String normalizeWhitespace(String text) {
        return String.valueOf(text == null ? "" : text).replaceAll("\\s+", " ").trim();
    }

    private String normalizePdfFilename(String filename) {
        String normalized = String.valueOf(filename == null ? "" : filename).trim();
        if (normalized.isBlank()) {
            throw KnowledgeApplicationException.validation("缺少文件名");
        }
        if (!normalized.toLowerCase().endsWith(".pdf")) {
            throw KnowledgeApplicationException.validation("仅支持 PDF 文件上传");
        }
        return normalized.length() > 180 ? normalized.substring(normalized.length() - 180) : normalized;
    }

    public record NotebookView(
            String id,
            String name,
            String icon,
            String description,
            int docCount,
            Instant createdAt
    ) {
    }

    public record DeleteNotebookResult(String message) {
    }

    public record NotebookKnowledgeStatus(
            String subjectId,
            String collectionName,
            long docCount,
            long sharedDocCount,
            long personalDocCount,
            long chapterCount,
            long examPatternCount,
            long questionCount,
            long urlCount,
            long pdfCount,
            long personalPdfCount,
            long personalUrlCount,
            boolean personalReady,
            boolean embeddingReady,
            boolean retrievalReady,
            String coverageLevel,
            double coverageScore,
            List<String> missingDocTypes,
            List<String> suggestedActions
    ) {
    }

    public record NotebookKnowledgeGenerationResult(
            String subjectId,
            String subjectName,
            int chapters,
            int totalChunks,
            List<String> chapterTitles,
            String message
    ) {
    }

    public record RetrievalContext(String notebookId, List<EvidenceChunkView> chunks, Map<String, Object> metadata) {
        public RetrievalContext(String notebookId, List<EvidenceChunkView> chunks) {
            this(notebookId, chunks, Map.of());
        }
    }

    public record EmbeddingBacklog(List<EmbeddingChunkView> chunks) {
    }

    public record UrlIngestResult(
            int totalUrls,
            int successfulUrls,
            int totalChunks,
            int mappedChunks,
            int unmappedChunks,
            String subjectId,
            String message
    ) {
    }

    public record PdfIngestResult(
            String filename,
            int totalPages,
            int totalChunks,
            int mappedChunks,
            int unmappedChunks,
            String subjectId,
            String message
    ) {
    }

    public record EvidenceChunkView(
            String id,
            String sourceType,
            String sourceId,
            String text,
            double score,
            Map<String, Object> metadata
    ) {
    }

    public record EmbeddingChunkView(
            String id,
            String notebookId,
            String sourceType,
            String sourceId,
            String vectorId,
            String embeddingStatus,
            String embeddingModel,
            Instant embeddedAt,
            String text,
            Map<String, Object> metadata
    ) {
    }
}
