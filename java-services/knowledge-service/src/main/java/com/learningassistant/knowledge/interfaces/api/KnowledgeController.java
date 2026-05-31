package com.learningassistant.knowledge.interfaces.api;

import com.learningassistant.contracts.generated.Contracts.IngestResponse;
import com.learningassistant.contracts.generated.Contracts.MessageResponse;
import com.learningassistant.contracts.generated.Contracts.Notebook;
import com.learningassistant.contracts.generated.Contracts.NotebookCreateRequest;
import com.learningassistant.contracts.generated.Contracts.NotebookKnowledgeGenerationResponse;
import com.learningassistant.contracts.generated.Contracts.NotebookKnowledgeStatus;
import com.learningassistant.contracts.generated.Contracts.UrlIngestRequest;
import com.learningassistant.knowledge.application.KnowledgeApplicationException;
import com.learningassistant.knowledge.application.KnowledgeApplicationService;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api")
public class KnowledgeController {
    private final KnowledgeApplicationService knowledgeApplicationService;
    private final KnowledgeAuthGuard authGuard = new KnowledgeAuthGuard();

    public KnowledgeController(KnowledgeApplicationService knowledgeApplicationService) {
        this.knowledgeApplicationService = knowledgeApplicationService;
    }

    @GetMapping({"/subjects", "/notebooks"})
    public List<Notebook> listNotebooks(
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId
    ) {
        return knowledgeApplicationService.listNotebooks(authGuard.requireAuthenticatedUser(authenticatedUserId))
                .stream()
                .map(KnowledgeContractMapper::notebook)
                .toList();
    }

    @PostMapping({"/subjects", "/notebooks"})
    @ResponseStatus(HttpStatus.CREATED)
    public Notebook createNotebook(
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId,
            @RequestBody NotebookCreateRequest request
    ) {
        return KnowledgeContractMapper.notebook(knowledgeApplicationService.createNotebook(
                authGuard.requireAuthenticatedUser(authenticatedUserId),
                request.name(),
                request.icon(),
                request.description()
        ));
    }

    @GetMapping({"/subjects/{subject_id}", "/notebooks/{subject_id}"})
    public Notebook getNotebook(
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId,
            @PathVariable("subject_id") String notebookId
    ) {
        return KnowledgeContractMapper.notebook(knowledgeApplicationService.getNotebook(
                authGuard.requireAuthenticatedUser(authenticatedUserId),
                notebookId
        ));
    }

    @PutMapping({"/subjects/{subject_id}", "/notebooks/{subject_id}"})
    public Notebook updateNotebook(
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId,
            @PathVariable("subject_id") String notebookId,
            @RequestBody NotebookCreateRequest request
    ) {
        return KnowledgeContractMapper.notebook(knowledgeApplicationService.updateNotebook(
                authGuard.requireAuthenticatedUser(authenticatedUserId),
                notebookId,
                request.name(),
                request.icon(),
                request.description()
        ));
    }

    @DeleteMapping({"/subjects/{subject_id}", "/notebooks/{subject_id}"})
    public MessageResponse deleteNotebook(
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId,
            @PathVariable("subject_id") String notebookId
    ) {
        return KnowledgeContractMapper.message(knowledgeApplicationService.deleteNotebook(
                authGuard.requireAuthenticatedUser(authenticatedUserId),
                notebookId
        ));
    }

    @GetMapping({"/notebooks/{subject_id}/knowledge/status", "/subjects/{subject_id}/knowledge/status"})
    public NotebookKnowledgeStatus notebookKnowledgeStatus(
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId,
            @PathVariable("subject_id") String notebookId
    ) {
        return KnowledgeContractMapper.knowledgeStatus(knowledgeApplicationService.getKnowledgeStatus(
                authGuard.requireAuthenticatedUser(authenticatedUserId),
                notebookId
        ));
    }

    @PostMapping({"/notebooks/{subject_id}/generate", "/subjects/{subject_id}/generate"})
    public NotebookKnowledgeGenerationResponse generateKnowledgeBase(
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId,
            @PathVariable("subject_id") String notebookId
    ) {
        return KnowledgeContractMapper.generation(
                knowledgeApplicationService.generateNotebookKnowledgeBase(
                        authGuard.requireAuthenticatedUser(authenticatedUserId),
                        notebookId
                )
        );
    }

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public IngestResponse uploadPdf(
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId,
            @RequestParam("file") MultipartFile file,
            @RequestParam(name = "subject_id", defaultValue = "data-structure") String notebookId
    ) {
        try {
            return KnowledgeContractMapper.pdfIngest(knowledgeApplicationService.ingestPdf(
                    authGuard.requireAuthenticatedUser(authenticatedUserId),
                    notebookId,
                    file.getOriginalFilename(),
                    file.getBytes()
            ));
        } catch (java.io.IOException exc) {
            throw KnowledgeApplicationException.validation("上传文件读取失败");
        }
    }

    @PostMapping("/upload/urls")
    public IngestResponse uploadUrls(
            @RequestHeader(name = "X-Authenticated-User-ID", required = false) String authenticatedUserId,
            @RequestBody UrlIngestRequest request
    ) {
        return KnowledgeContractMapper.urlIngest(knowledgeApplicationService.ingestUrls(
                authGuard.requireAuthenticatedUser(authenticatedUserId),
                request.subjectId(),
                request.urls()
        ));
    }
}
