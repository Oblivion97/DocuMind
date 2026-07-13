package com.knowledgebase.document.api;

import com.knowledgebase.common.ApiException;
import com.knowledgebase.document.application.DocumentService;
import com.knowledgebase.document.domain.Document;
import com.knowledgebase.processing.domain.Job;
import com.knowledgebase.processing.infrastructure.JobRepository;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/documents")
public class DocumentController {

    private final DocumentService documentService;
    private final JobRepository jobRepository;

    public DocumentController(DocumentService documentService, JobRepository jobRepository) {
        this.documentService = documentService;
        this.jobRepository = jobRepository;
    }

    @PostMapping
    public ResponseEntity<?> upload(@RequestParam("file") MultipartFile file,
                                     @RequestParam(value = "module", required = false) String module,
                                     @RequestParam(value = "category", required = false) String category,
                                     @RequestParam(value = "uploadedBy", required = false) String uploadedBy,
                                     @RequestParam(value = "replace", defaultValue = "false") boolean replace) {
        if (file.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "FILE_REQUIRED", "file is required");
        }
        try {
            Document saved = documentService.upload(file, module, category, uploadedBy, replace);
            return ResponseEntity.status(HttpStatus.CREATED).body(DocumentResponse.from(saved));
        } catch (DocumentService.DuplicateDocumentException e) {
            Document existing = e.getExisting();
            throw new ApiException(HttpStatus.CONFLICT, "DOCUMENT_DUPLICATE",
                    "A document with this checksum already exists.",
                    Map.of("existingDocumentId", existing.getId(), "options", List.of("replace", "keep_both", "cancel")));
        } catch (IOException e) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "UPLOAD_FAILED", e.getMessage());
        }
    }

    @GetMapping
    public Map<String, Object> list(@RequestParam(defaultValue = "0") int page,
                                     @RequestParam(defaultValue = "20") int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAGINATION",
                    "page must be >= 0 and size must be between 1 and 100");
        }
        var result = documentService.list(page, size);
        Map<String, Object> body = new HashMap<>();
        body.put("items", result.getContent().stream().map(DocumentResponse::from).toList());
        body.put("page", page);
        body.put("size", size);
        body.put("totalElements", result.getTotalElements());
        body.put("totalPages", result.getTotalPages());
        return body;
    }

    @GetMapping("/{id}")
    public DocumentResponse get(@PathVariable UUID id) {
        return documentService.findById(id)
                .map(DocumentResponse::from)
                .orElseThrow(() -> notFound(id));
    }

    @GetMapping("/{id}/status")
    public Map<String, Object> status(@PathVariable UUID id) {
        Document d = documentService.findById(id).orElseThrow(() -> notFound(id));
        List<Job> jobs = jobRepository.findByDocumentId(id);
        Job latest = jobs.stream()
                .max((a, b) -> a.getCreatedAt().compareTo(b.getCreatedAt()))
                .orElse(null);
        Map<String, Object> body = new HashMap<>();
        body.put("documentId", d.getId());
        body.put("documentStatus", d.getStatus());
        body.put("jobStatus", latest != null ? latest.getStatus() : null);
        body.put("jobStage", latest != null ? latest.getStage() : null);
        body.put("error", latest != null ? latest.getError() : null);
        return body;
    }

    @GetMapping("/{id}/file")
    public ResponseEntity<?> file(@PathVariable UUID id) {
        Document d = documentService.findById(id).orElseThrow(() -> notFound(id));
        FileSystemResource resource = new FileSystemResource(Paths.get(d.getFilePath()));
        if (!resource.exists()) {
            throw notFound(id);
        }
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + d.getName() + "\"")
                .body(resource);
    }

    private ApiException notFound(UUID id) {
        return new ApiException(HttpStatus.NOT_FOUND, "DOCUMENT_NOT_FOUND", "No document with id " + id);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<?> delete(@PathVariable UUID id) {
        documentService.delete(id);
        return ResponseEntity.noContent().build();
    }
}
