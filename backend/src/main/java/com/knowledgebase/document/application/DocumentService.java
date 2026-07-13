package com.knowledgebase.document.application;

import com.knowledgebase.config.StorageProperties;
import com.knowledgebase.document.domain.Document;
import com.knowledgebase.document.infrastructure.DocumentRepository;
import com.knowledgebase.processing.domain.Job;
import com.knowledgebase.processing.infrastructure.JobRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

@Service
public class DocumentService {

    private final DocumentRepository documentRepository;
    private final JobRepository jobRepository;
    private final StorageProperties storageProperties;

    public DocumentService(DocumentRepository documentRepository,
                            JobRepository jobRepository,
                            StorageProperties storageProperties) {
        this.documentRepository = documentRepository;
        this.jobRepository = jobRepository;
        this.storageProperties = storageProperties;
    }

    public static class DuplicateDocumentException extends RuntimeException {
        private final Document existing;
        public DuplicateDocumentException(Document existing) {
            super("Document with this checksum already exists: " + existing.getId());
            this.existing = existing;
        }
        public Document getExisting() { return existing; }
    }

    @Transactional
    public Document upload(MultipartFile file, String module, String category, String uploadedBy) throws IOException {
        return upload(file, module, category, uploadedBy, false);
    }

    /**
     * {@code replaceExisting=true} implements spec 6.1's "replace" duplicate-resolution choice:
     * the prior version is soft-deleted (recoverable, not destroyed — consistent with
     * {@link #delete}) and a new document row is inserted at {@code version = previous + 1}
     * with the same checksum, then reprocessed from scratch. {@code false} keeps the original
     * behavior of throwing on a checksum collision.
     */
    @Transactional
    public Document upload(MultipartFile file, String module, String category, String uploadedBy,
                            boolean replaceExisting) throws IOException {
        String checksum = sha256(file.getInputStream());

        Optional<Document> existing = documentRepository.findByChecksum(checksum);
        int nextVersion = 1;
        if (existing.isPresent()) {
            if (!replaceExisting) {
                throw new DuplicateDocumentException(existing.get());
            }
            Document old = existing.get();
            nextVersion = old.getVersion() + 1;
            old.setDeletedAt(java.time.OffsetDateTime.now());
            // saveAndFlush, not save: Hibernate orders all pending INSERTs before UPDATEs within
            // a flush regardless of code order, so a plain save() here would let the new row's
            // INSERT hit the partial unique index before this soft-delete UPDATE actually lands
            // — a real 500 caught by testing this live, not a hypothetical.
            documentRepository.saveAndFlush(old);
        }

        Path storageDir = Paths.get(storageProperties.getStoragePath());
        Files.createDirectories(storageDir);

        String storedFileName = UUID.randomUUID() + "_" + sanitizeFileName(file.getOriginalFilename());
        Path target = storageDir.resolve(storedFileName);
        try (InputStream in = file.getInputStream()) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }

        Document document = new Document();
        document.setName(file.getOriginalFilename());
        document.setVersion(nextVersion);
        document.setModule(module);
        document.setCategory(category);
        document.setUploadedBy(uploadedBy);
        document.setStatus("pending");
        document.setChecksum(checksum);
        document.setFilePath(target.toString());
        Document saved = documentRepository.save(document);

        Job job = new Job();
        job.setDocumentId(saved.getId());
        job.setStatus("pending");
        jobRepository.save(job);

        return saved;
    }

    public Optional<Document> findById(UUID id) {
        return documentRepository.findById(id);
    }

    public org.springframework.data.domain.Page<Document> list(int page, int size) {
        return documentRepository.findAll(org.springframework.data.domain.PageRequest.of(page, size));
    }

    @Transactional
    public void delete(UUID id) {
        documentRepository.findById(id).ifPresent(doc -> {
            doc.setDeletedAt(java.time.OffsetDateTime.now());
            documentRepository.save(doc);
        });
    }

    private String sanitizeFileName(String name) {
        if (name == null) return "upload.pdf";
        return name.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private String sha256(InputStream inputStream) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int read;
            try (InputStream in = inputStream) {
                while ((read = in.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
