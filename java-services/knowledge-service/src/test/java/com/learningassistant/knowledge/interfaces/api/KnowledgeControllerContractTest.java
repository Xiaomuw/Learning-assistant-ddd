package com.learningassistant.knowledge.interfaces.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.learningassistant.contracts.generated.Contracts;
import com.learningassistant.contracts.generated.Contracts.IngestResponse;
import com.learningassistant.contracts.generated.Contracts.Notebook;
import com.learningassistant.contracts.generated.Contracts.NotebookCreateRequest;
import com.learningassistant.contracts.generated.Contracts.NotebookKnowledgeStatus;
import com.learningassistant.contracts.generated.Contracts.UrlIngestRequest;
import com.learningassistant.knowledge.application.KnowledgeApplicationService;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.multipart.MultipartFile;

class KnowledgeControllerContractTest {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void publicKnowledgeRoutesStayAlignedWithGeneratedOpenApiOperations() throws Exception {
        Method listNotebooks = KnowledgeController.class.getMethod("listNotebooks", String.class);
        assertRoute(listNotebooks, Contracts.PublicApiOperations.LIST_NOTEBOOKS);
        assertRoute(listNotebooks, Contracts.PublicApiOperations.LIST_SUBJECTS);

        Method createNotebook = KnowledgeController.class.getMethod(
                "createNotebook",
                String.class,
                NotebookCreateRequest.class
        );
        assertRoute(createNotebook, Contracts.PublicApiOperations.CREATE_NOTEBOOK);
        assertRoute(createNotebook, Contracts.PublicApiOperations.CREATE_SUBJECT);
        assertResponseStatus(createNotebook, Contracts.PublicApiOperations.CREATE_NOTEBOOK, HttpStatus.CREATED);
        assertResponseStatus(createNotebook, Contracts.PublicApiOperations.CREATE_SUBJECT, HttpStatus.CREATED);

        Method getNotebook = KnowledgeController.class.getMethod("getNotebook", String.class, String.class);
        assertRoute(getNotebook, Contracts.PublicApiOperations.GET_NOTEBOOK);
        assertRoute(getNotebook, Contracts.PublicApiOperations.GET_SUBJECT);

        Method updateNotebook = KnowledgeController.class.getMethod(
                "updateNotebook",
                String.class,
                String.class,
                NotebookCreateRequest.class
        );
        assertRoute(updateNotebook, Contracts.PublicApiOperations.UPDATE_NOTEBOOK);
        assertRoute(updateNotebook, Contracts.PublicApiOperations.UPDATE_SUBJECT);

        Method deleteNotebook = KnowledgeController.class.getMethod("deleteNotebook", String.class, String.class);
        assertRoute(deleteNotebook, Contracts.PublicApiOperations.DELETE_NOTEBOOK);
        assertRoute(deleteNotebook, Contracts.PublicApiOperations.DELETE_SUBJECT);

        Method status = KnowledgeController.class.getMethod(
                "notebookKnowledgeStatus",
                String.class,
                String.class
        );
        assertRoute(status, Contracts.PublicApiOperations.NOTEBOOK_KNOWLEDGE_STATUS);
        assertRoute(status, Contracts.PublicApiOperations.SUBJECT_KNOWLEDGE_STATUS);

        Method generate = KnowledgeController.class.getMethod("generateKnowledgeBase", String.class, String.class);
        assertRoute(generate, Contracts.PublicApiOperations.GENERATE_NOTEBOOK_KNOWLEDGE_BASE);
        assertRoute(generate, Contracts.PublicApiOperations.GENERATE_SUBJECT_KNOWLEDGE_BASE);

        Method uploadPdf = KnowledgeController.class.getMethod(
                "uploadPdf",
                String.class,
                MultipartFile.class,
                String.class
        );
        assertRoute(uploadPdf, Contracts.PublicApiOperations.UPLOAD_PDF);
        assertThat(uploadPdf.getAnnotation(PostMapping.class).consumes())
                .containsExactly(MediaType.MULTIPART_FORM_DATA_VALUE);

        Method uploadUrls = KnowledgeController.class.getMethod("uploadUrls", String.class, UrlIngestRequest.class);
        assertRoute(uploadUrls, Contracts.PublicApiOperations.UPLOAD_URLS);
    }

    @Test
    void listNotebookUsesGeneratedResponseContract() {
        KnowledgeApplicationService service = mock(KnowledgeApplicationService.class);
        KnowledgeController controller = new KnowledgeController(service);
        when(service.listNotebooks("u1")).thenReturn(List.of(
                new KnowledgeApplicationService.NotebookView(
                        "data-structure",
                        "数据结构",
                        "database",
                        "默认知识库",
                        6,
                        Instant.parse("2026-01-01T00:00:00Z")
                )
        ));

        List<Notebook> response = controller.listNotebooks("u1");

        assertThat(response).hasSize(1);
        assertThat(response.getFirst().id()).isEqualTo("data-structure");
        assertThat(response.getFirst().name()).isEqualTo("数据结构");
        assertThat(response.getFirst().docCount()).isEqualTo(6);
    }

    @Test
    void createNotebookUsesGeneratedRequestAndResponseContract() throws Exception {
        KnowledgeApplicationService service = mock(KnowledgeApplicationService.class);
        KnowledgeController controller = new KnowledgeController(service);
        NotebookCreateRequest request = objectMapper.readValue("""
                {
                  "name": "算法笔记",
                  "icon": "book",
                  "description": "图和动态规划"
                }
                """, NotebookCreateRequest.class);
        when(service.createNotebook("u1", "算法笔记", "book", "图和动态规划"))
                .thenReturn(new KnowledgeApplicationService.NotebookView(
                        "nb1",
                        "算法笔记",
                        "book",
                        "图和动态规划",
                        3,
                        Instant.parse("2026-01-01T00:00:00Z")
                ));

        Notebook response = controller.createNotebook("u1", request);

        assertThat(response.id()).isEqualTo("nb1");
        assertThat(response.name()).isEqualTo("算法笔记");
        assertThat(response.icon()).isEqualTo("book");
        assertThat(response.description()).isEqualTo("图和动态规划");
        assertThat(response.docCount()).isEqualTo(3);
        assertThat(response.createdAt()).isEqualTo("2026-01-01T00:00:00Z");
    }

    @Test
    void getNotebookUsesGeneratedResponseContract() {
        KnowledgeApplicationService service = mock(KnowledgeApplicationService.class);
        KnowledgeController controller = new KnowledgeController(service);
        when(service.getNotebook("u1", "nb1"))
                .thenReturn(new KnowledgeApplicationService.NotebookView(
                        "nb1",
                        "系统设计",
                        "layers",
                        "DDD 服务拆分",
                        5,
                        Instant.parse("2026-01-02T00:00:00Z")
                ));

        Notebook response = controller.getNotebook("u1", "nb1");

        assertThat(response.id()).isEqualTo("nb1");
        assertThat(response.name()).isEqualTo("系统设计");
        assertThat(response.description()).isEqualTo("DDD 服务拆分");
        assertThat(response.docCount()).isEqualTo(5);
        verify(service).getNotebook("u1", "nb1");
    }

    @Test
    void updateNotebookUsesGeneratedRequestAndResponseContract() throws Exception {
        KnowledgeApplicationService service = mock(KnowledgeApplicationService.class);
        KnowledgeController controller = new KnowledgeController(service);
        NotebookCreateRequest request = objectMapper.readValue("""
                {
                  "name": "系统设计更新",
                  "icon": "layers",
                  "description": "更新后的 DDD 服务拆分"
                }
                """, NotebookCreateRequest.class);
        when(service.updateNotebook("u1", "nb1", "系统设计更新", "layers", "更新后的 DDD 服务拆分"))
                .thenReturn(new KnowledgeApplicationService.NotebookView(
                        "nb1",
                        "系统设计更新",
                        "layers",
                        "更新后的 DDD 服务拆分",
                        7,
                        Instant.parse("2026-01-03T00:00:00Z")
                ));

        Notebook response = controller.updateNotebook("u1", "nb1", request);

        assertThat(response.id()).isEqualTo("nb1");
        assertThat(response.name()).isEqualTo("系统设计更新");
        assertThat(response.description()).isEqualTo("更新后的 DDD 服务拆分");
        assertThat(response.docCount()).isEqualTo(7);
        verify(service).updateNotebook("u1", "nb1", "系统设计更新", "layers", "更新后的 DDD 服务拆分");
    }

    @Test
    void notebookAndLegacySubjectRoutesStayOnSameHandlers() throws Exception {
        assertThat(KnowledgeController.class.getMethod("listNotebooks", String.class)
                .getAnnotation(GetMapping.class)
                .value())
                .containsExactlyInAnyOrder("/subjects", "/notebooks");
        assertThat(KnowledgeController.class.getMethod("createNotebook", String.class, NotebookCreateRequest.class)
                .getAnnotation(PostMapping.class)
                .value())
                .containsExactlyInAnyOrder("/subjects", "/notebooks");
        assertThat(KnowledgeController.class.getMethod("getNotebook", String.class, String.class)
                .getAnnotation(GetMapping.class)
                .value())
                .containsExactlyInAnyOrder("/subjects/{subject_id}", "/notebooks/{subject_id}");
        assertThat(KnowledgeController.class.getMethod("updateNotebook", String.class, String.class, NotebookCreateRequest.class)
                .getAnnotation(PutMapping.class)
                .value())
                .containsExactlyInAnyOrder("/subjects/{subject_id}", "/notebooks/{subject_id}");
        assertThat(KnowledgeController.class.getMethod("deleteNotebook", String.class, String.class)
                .getAnnotation(DeleteMapping.class)
                .value())
                .containsExactlyInAnyOrder("/subjects/{subject_id}", "/notebooks/{subject_id}");
        assertThat(KnowledgeController.class.getMethod("notebookKnowledgeStatus", String.class, String.class)
                .getAnnotation(GetMapping.class)
                .value())
                .containsExactlyInAnyOrder("/notebooks/{subject_id}/knowledge/status", "/subjects/{subject_id}/knowledge/status");
        assertThat(KnowledgeController.class.getMethod("generateKnowledgeBase", String.class, String.class)
                .getAnnotation(PostMapping.class)
                .value())
                .containsExactlyInAnyOrder("/notebooks/{subject_id}/generate", "/subjects/{subject_id}/generate");
    }

    @Test
    void statusUsesGeneratedNotebookKnowledgeStatusContract() {
        KnowledgeApplicationService service = mock(KnowledgeApplicationService.class);
        KnowledgeController controller = new KnowledgeController(service);
        when(service.getKnowledgeStatus("u1", "data-structure"))
                .thenReturn(new KnowledgeApplicationService.NotebookKnowledgeStatus(
                        "data-structure",
                        "kb_data-structure",
                        6,
                        2,
                        4,
                        0,
                        0,
                        0,
                        3,
                        1,
                        1,
                        3,
                        true,
                        true,
                        true,
                        Contracts.NotebookKnowledgeCoverageLevels.READY,
                        1.0d,
                        List.of(),
                        List.of()
                ));

        NotebookKnowledgeStatus response = controller.notebookKnowledgeStatus("u1", "data-structure");

        assertThat(response.subjectId()).isEqualTo("data-structure");
        assertThat(response.collectionName()).isEqualTo("kb_data-structure");
        assertThat(response.docCount()).isEqualTo(6);
        assertThat(response.sharedDocCount()).isEqualTo(2);
        assertThat(response.personalDocCount()).isEqualTo(4);
        assertThat(response.urlCount()).isEqualTo(3);
        assertThat(response.pdfCount()).isEqualTo(1);
        assertThat(response.personalUrlCount()).isEqualTo(3);
        assertThat(response.personalPdfCount()).isEqualTo(1);
        assertThat(response.personalReady()).isTrue();
        assertThat(response.embeddingReady()).isTrue();
        assertThat(response.retrievalReady()).isTrue();
        assertThat(response.coverageLevel()).isEqualTo(Contracts.NotebookKnowledgeCoverageLevels.READY);
        assertThat(response.coverageScore()).isEqualTo(1.0d);
        assertThat(response.missingDocTypes()).isEmpty();
        assertThat(response.suggestedActions()).isEmpty();
    }

    @Test
    void uploadUrlsUsesGeneratedRequestAndUnifiedIngestResponseContract() throws Exception {
        KnowledgeApplicationService service = mock(KnowledgeApplicationService.class);
        KnowledgeController controller = new KnowledgeController(service);
        UrlIngestRequest request = objectMapper.readValue("""
                {
                  "subject_id": "data-structure",
                  "urls": ["https://example.com/a"]
                }
                """, UrlIngestRequest.class);
        when(service.ingestUrls("u1", "data-structure", List.of("https://example.com/a")))
                .thenReturn(new KnowledgeApplicationService.UrlIngestResult(
                        1,
                        1,
                        2,
                        0,
                        2,
                        "data-structure",
                        "成功抓取 1/1 个网页"
                ));

        IngestResponse response = controller.uploadUrls("u1", request);

        assertThat(response.subjectId()).isEqualTo("data-structure");
        assertThat(response.totalUrls()).isEqualTo(1);
        assertThat(response.successfulUrls()).isEqualTo(1);
        assertThat(response.totalChunks()).isEqualTo(2);
        assertThat(response.indexedCount()).isEqualTo(2);
        assertThat(response.mappedChunks()).isZero();
        assertThat(response.unmappedChunks()).isEqualTo(2);
        assertThat(response.message()).isEqualTo("成功抓取 1/1 个网页");
    }

    @Test
    void uploadPdfUsesGeneratedUnifiedIngestResponseContract() throws Exception {
        KnowledgeApplicationService service = mock(KnowledgeApplicationService.class);
        KnowledgeController controller = new KnowledgeController(service);
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "notes.pdf",
                "application/pdf",
                "pdf-content".getBytes(java.nio.charset.StandardCharsets.UTF_8)
        );
        when(service.ingestPdf(eq("u1"), eq("data-structure"), eq("notes.pdf"), any(byte[].class)))
                .thenReturn(new KnowledgeApplicationService.PdfIngestResult(
                        "notes.pdf",
                        4,
                        5,
                        0,
                        5,
                        "data-structure",
                        "上传并入库成功"
                ));

        IngestResponse response = controller.uploadPdf("u1", file, "data-structure");

        assertThat(response.filename()).isEqualTo("notes.pdf");
        assertThat(response.totalPages()).isEqualTo(4);
        assertThat(response.totalChunks()).isEqualTo(5);
        assertThat(response.indexedCount()).isEqualTo(5);
        assertThat(response.subjectId()).isEqualTo("data-structure");
        assertThat(response.message()).isEqualTo("上传并入库成功");
        verify(service).ingestPdf(eq("u1"), eq("data-structure"), eq("notes.pdf"), any(byte[].class));
    }

    @Test
    void deleteNotebookReturnsGeneratedMessageResponseContract() {
        KnowledgeApplicationService service = mock(KnowledgeApplicationService.class);
        KnowledgeController controller = new KnowledgeController(service);
        when(service.deleteNotebook("u1", "nb1"))
                .thenReturn(new KnowledgeApplicationService.DeleteNotebookResult("已删除 notebook"));

        var response = controller.deleteNotebook("u1", "nb1");

        assertThat(response.message()).isEqualTo("已删除 notebook");
    }

    private void assertRoute(Method method, Contracts.ApiOperation operation) {
        assertThat(methodPath(method, operation.method())).contains(operation.path());
    }

    private String[] methodPath(Method method, String httpMethod) {
        return switch (httpMethod) {
            case "DELETE" -> mappingPath(
                    method.getAnnotation(DeleteMapping.class).value(),
                    method.getAnnotation(DeleteMapping.class).path()
            );
            case "GET" -> mappingPath(
                    method.getAnnotation(GetMapping.class).value(),
                    method.getAnnotation(GetMapping.class).path()
            );
            case "POST" -> mappingPath(
                    method.getAnnotation(PostMapping.class).value(),
                    method.getAnnotation(PostMapping.class).path()
            );
            case "PUT" -> mappingPath(
                    method.getAnnotation(PutMapping.class).value(),
                    method.getAnnotation(PutMapping.class).path()
            );
            default -> throw new IllegalArgumentException("Unsupported HTTP method in contract: " + httpMethod);
        };
    }

    private String[] mappingPath(String[] value, String[] path) {
        return value.length == 0 ? path : value;
    }

    private void assertResponseStatus(Method method, Contracts.ApiOperation operation, HttpStatus expectedStatus) {
        ResponseStatus responseStatus = method.getAnnotation(ResponseStatus.class);
        assertThat(responseStatus).isNotNull();
        HttpStatus effectiveStatus = responseStatus.code() == HttpStatus.INTERNAL_SERVER_ERROR
                ? responseStatus.value()
                : responseStatus.code();
        assertThat(effectiveStatus).isEqualTo(expectedStatus);
        assertThat(operation.successStatuses()).containsExactly(expectedStatus.value());
    }
}
