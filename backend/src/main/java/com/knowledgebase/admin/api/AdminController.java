package com.knowledgebase.admin.api;

import com.knowledgebase.config.StorageProperties;
import com.knowledgebase.document.infrastructure.DocumentRepository;
import com.knowledgebase.processing.domain.Job;
import com.knowledgebase.processing.infrastructure.JobRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

@RestController
@RequestMapping("/api/v1/admin")
public class AdminController {

    private final JobRepository jobRepository;
    private final DocumentRepository documentRepository;
    private final StorageProperties storageProperties;

    public AdminController(JobRepository jobRepository, DocumentRepository documentRepository, StorageProperties storageProperties) {
        this.jobRepository = jobRepository;
        this.documentRepository = documentRepository;
        this.storageProperties = storageProperties;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        long pending = jobRepository.countByStatus("pending");
        long processing = jobRepository.countByStatus("processing");
        long failed = jobRepository.countByStatus("failed");
        List<Job> failedJobs = jobRepository.findByStatus("failed");

        Map<String, Object> body = new HashMap<>();
        body.put("pendingJobs", pending);
        body.put("processingJobs", processing);
        body.put("failedJobs", failed);
        body.put("failedJobDetails", failedJobs.stream().map(j -> Map.of(
                "jobId", j.getId(),
                "documentId", j.getDocumentId(),
                "error", j.getError() != null ? j.getError() : ""
        )).toList());
        body.put("totalDocuments", documentRepository.count());
        body.put("storageBytes", storageBytes());
        return body;
    }

    private long storageBytes() {
        Path storageDir = Path.of(storageProperties.getStoragePath());
        if (!Files.exists(storageDir)) {
            return 0;
        }
        try (Stream<Path> walk = Files.walk(storageDir)) {
            return walk.filter(Files::isRegularFile)
                    .mapToLong(p -> {
                        try {
                            return Files.size(p);
                        } catch (IOException e) {
                            return 0;
                        }
                    })
                    .sum();
        } catch (IOException e) {
            return 0;
        }
    }
}
