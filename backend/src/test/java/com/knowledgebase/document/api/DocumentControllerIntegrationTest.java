package com.knowledgebase.document.api;

import com.knowledgebase.support.PostgresTestContainer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Path;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real Postgres via Testcontainers (Flyway-migrated exactly as production would be) + real
 * Spring MVC dispatch — proves the upload/dedupe/soft-delete contract end-to-end against actual
 * infra, not mocks. Doesn't touch the embedder/OCR pipeline (JobWorker runs but has nowhere
 * reachable to embed against in this environment) since these assertions only care about the
 * document/upload layer, which completes synchronously before any async job processing matters.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
class DocumentControllerIntegrationTest {

    @TempDir
    static Path storageDir;

    @Autowired
    private MockMvc mockMvc;

    @BeforeAll
    static void ensureContainerStarted() {
        // container startup is triggered by the static initializer in PostgresTestContainer
    }

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        PostgresTestContainer.registerProperties(registry);
        registry.add("documind.storage-path", () -> storageDir.toString());
    }

    private MockMultipartFile pdf(String filename, String uniqueContent) {
        byte[] content = ("%PDF-1.4 fake pdf content for test - " + uniqueContent).getBytes();
        return new MockMultipartFile("file", filename, "application/pdf", content);
    }

    @Test
    void uploadThenGetReturnsTheSameDocument() throws Exception {
        String response = mockMvc.perform(multipart("/api/v1/documents").file(pdf("first.pdf", "unique-a")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("first.pdf"))
                .andExpect(jsonPath("$.status").value("pending"))
                .andReturn().getResponse().getContentAsString();

        String id = response.split("\"id\":\"")[1].split("\"")[0];

        mockMvc.perform(get("/api/v1/documents/{id}", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("first.pdf"));
    }

    @Test
    void duplicateChecksumUploadIsRejectedWithConflict() throws Exception {
        mockMvc.perform(multipart("/api/v1/documents").file(pdf("dup1.pdf", "same-content")))
                .andExpect(status().isCreated());

        mockMvc.perform(multipart("/api/v1/documents").file(pdf("dup2.pdf", "same-content")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("DOCUMENT_DUPLICATE"));
    }

    @Test
    void softDeletedDocumentIsExcludedThenChecksumIsReusable() throws Exception {
        String response = mockMvc.perform(multipart("/api/v1/documents").file(pdf("del.pdf", "delete-me")))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String id = response.split("\"id\":\"")[1].split("\"")[0];

        mockMvc.perform(delete("/api/v1/documents/{id}", id))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/documents/{id}", id))
                .andExpect(status().isNotFound());

        // same checksum (same content) must be re-uploadable after soft delete, not blocked by
        // a stale unique constraint
        mockMvc.perform(multipart("/api/v1/documents").file(pdf("del-again.pdf", "delete-me")))
                .andExpect(status().isCreated());
    }

    @Test
    void missingFileReturnsValidationError() throws Exception {
        mockMvc.perform(multipart("/api/v1/documents"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").exists());
    }
}
