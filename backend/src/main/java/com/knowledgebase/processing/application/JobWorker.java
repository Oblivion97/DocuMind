package com.knowledgebase.processing.application;

import com.knowledgebase.document.domain.Document;
import com.knowledgebase.document.infrastructure.DocumentRepository;
import com.knowledgebase.document.domain.Page;
import com.knowledgebase.document.infrastructure.PageRepository;
import com.knowledgebase.processing.domain.Job;
import com.knowledgebase.processing.infrastructure.EmbeddingClient;
import com.knowledgebase.processing.infrastructure.JobRepository;
import com.knowledgebase.processing.infrastructure.OcrRunner;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import java.awt.image.BufferedImage;
import java.io.File;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Single-threaded job poller — THE core sustainability mechanism (spec section 4).
 * Runs on the pool-size=1 TaskScheduler configured in SchedulingConfig; exactly one
 * job is ever "processing" at a time, enforced by picking one job per tick and
 * running its full pipeline synchronously before returning.
 */
@Component
public class JobWorker {

    private static final Logger log = LoggerFactory.getLogger(JobWorker.class);
    private static final int MIN_TEXT_CHARS_PER_PAGE = 20;

    private final JobRepository jobRepository;
    private final DocumentRepository documentRepository;
    private final PageRepository pageRepository;
    private final ChunkingService chunkingService;
    private final EmbeddingClient embeddingClient;
    private final OcrRunner ocrRunner;
    private final JdbcTemplate jdbcTemplate;
    private final VocabularyService vocabularyService;

    public JobWorker(JobRepository jobRepository,
                      DocumentRepository documentRepository,
                      PageRepository pageRepository,
                      ChunkingService chunkingService,
                      EmbeddingClient embeddingClient,
                      OcrRunner ocrRunner,
                      JdbcTemplate jdbcTemplate,
                      VocabularyService vocabularyService) {
        this.jobRepository = jobRepository;
        this.documentRepository = documentRepository;
        this.pageRepository = pageRepository;
        this.chunkingService = chunkingService;
        this.embeddingClient = embeddingClient;
        this.ocrRunner = ocrRunner;
        this.jdbcTemplate = jdbcTemplate;
        this.vocabularyService = vocabularyService;
    }

    /**
     * If the app was killed mid-job, that job's row is stuck at status='processing'
     * forever (pollAndProcess only ever picks up 'pending'). Recover on startup by
     * marking any such orphaned job as failed so it doesn't sit unprocessed forever;
     * the document status is reset accordingly.
     */
    @PostConstruct
    public void recoverOrphanedJobs() {
        List<Job> stuck = jobRepository.findByStatus("processing");
        for (Job job : stuck) {
            log.warn("Recovering orphaned job {} for document {} (was stuck in 'processing', likely interrupted by a restart)",
                    job.getId(), job.getDocumentId());
            job.setStatus("failed");
            job.setError("interrupted by application restart");
            job.setCompletedAt(OffsetDateTime.now());
            jobRepository.save(job);
            documentRepository.findById(job.getDocumentId()).ifPresent(d -> {
                d.setStatus("failed");
                documentRepository.save(d);
            });
        }
    }

    @Scheduled(fixedDelay = 5000)
    public void pollAndProcess() {
        Optional<Job> maybeJob = jobRepository.findFirstByStatusOrderByCreatedAtAsc("pending");
        if (maybeJob.isEmpty()) {
            return;
        }
        Job job = maybeJob.get();
        job.setStatus("processing");
        job.setStartedAt(OffsetDateTime.now());
        jobRepository.save(job);

        try {
            processDocument(job);
            job.setStatus("completed");
            job.setCompletedAt(OffsetDateTime.now());
            jobRepository.save(job);
        } catch (Exception e) {
            log.error("Job {} failed for document {}", job.getId(), job.getDocumentId(), e);
            job.setStatus("failed");
            job.setError(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            job.setCompletedAt(OffsetDateTime.now());
            jobRepository.save(job);
            documentRepository.findById(job.getDocumentId()).ifPresent(d -> {
                d.setStatus("failed");
                documentRepository.save(d);
            });
        }
    }

    private void processDocument(Job job) throws Exception {
        Document document = documentRepository.findById(job.getDocumentId())
                .orElseThrow(() -> new IllegalStateException("document not found: " + job.getDocumentId()));

        document.setStatus("ocr_running");
        documentRepository.save(document);
        job.setStage("ocr");
        jobRepository.save(job);

        File pdfFile = new File(document.getFilePath());
        try (PDDocument pdDocument = PDDocument.load(pdfFile)) {
            int pageCount = pdDocument.getNumberOfPages();
            document.setPageCount(pageCount);
            documentRepository.save(document);

            PDFTextStripper stripper = new PDFTextStripper();
            PDFRenderer renderer = new PDFRenderer(pdDocument);

            for (int i = 0; i < pageCount; i++) {
                int pageNumber = i + 1;
                stripper.setStartPage(pageNumber);
                stripper.setEndPage(pageNumber);
                String extracted = stripper.getText(pdDocument);

                Page page = new Page();
                page.setDocumentId(document.getId());
                page.setPageNumber(pageNumber);

                if (extracted != null && extracted.strip().length() >= MIN_TEXT_CHARS_PER_PAGE) {
                    page.setOcrRequired(false);
                    page.setText(stripNullBytes(extracted));
                } else {
                    page.setOcrRequired(true);
                    BufferedImage image = renderer.renderImageWithDPI(i, 200, ImageType.GRAY);
                    String ocrText = ocrRunner.ocrImage(image);
                    page.setText(stripNullBytes(ocrText));
                }
                pageRepository.save(page);
            }
        }

        job.setStage("chunk");
        jobRepository.save(job);
        document.setStatus("embedding");
        documentRepository.save(document);

        List<Page> pages = pageRepository.findByDocumentIdOrderByPageNumberAsc(document.getId());
        for (Page page : pages) {
            List<ChunkingService.TextChunk> textChunks = chunkingService.chunk(page.getText());
            if (textChunks.isEmpty()) {
                continue;
            }

            job.setStage("embed");
            jobRepository.save(job);

            List<float[]> vectors = embeddingClient.embed(textChunks.stream().map(ChunkingService.TextChunk::text).toList());

            for (int i = 0; i < textChunks.size(); i++) {
                ChunkingService.TextChunk tc = textChunks.get(i);
                insertChunk(page.getId(), tc, vectors.get(i));
                vocabularyService.indexText(tc.text());
            }
        }

        job.setStage("index");
        jobRepository.save(job);
        document.setStatus("ready");
        documentRepository.save(document);
    }

    private void insertChunk(UUID pageId, ChunkingService.TextChunk chunk, float[] embedding) {
        String vectorLiteral = toVectorLiteral(embedding);
        jdbcTemplate.update(
                "INSERT INTO chunks (page_id, chunk_order, chunk_text, embedding, start_line, end_line) " +
                        "VALUES (?, ?, ?, ?::vector, ?, ?)",
                pageId, chunk.order(), chunk.text(), vectorLiteral, chunk.startLine(), chunk.endLine()
        );
    }

    private String toVectorLiteral(float[] embedding) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < embedding.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(embedding[i]);
        }
        sb.append(']');
        return sb.toString();
    }

    /**
     * Postgres {@code text} columns reject the NUL byte (0x00) outright — both PDFBox's direct
     * text extraction and Tesseract OCR output can occasionally contain it (seen live on a
     * large real-world PDF: insert failed with "invalid byte sequence for encoding UTF8: 0x00").
     * Stripping here, once, at the point of extraction covers both pages.text and everything
     * chunked from it downstream, rather than needing every later insert site to guard against it.
     */
    private String stripNullBytes(String text) {
        return text == null ? null : text.replace("\u0000", "");
    }
}
