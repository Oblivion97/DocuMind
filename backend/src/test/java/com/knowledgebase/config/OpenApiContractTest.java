package com.knowledgebase.config;

import com.knowledgebase.support.PostgresTestContainer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Contract test (spec 9.4's third pyramid tier): asserts the generated OpenAPI document still
 * describes the real, wired-up endpoints — catches an accidental removal/rename of a controller
 * mapping showing up as silent API drift instead of a build failure.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
class OpenApiContractTest {

    @Autowired
    private MockMvc mockMvc;

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        PostgresTestContainer.registerProperties(registry);
    }

    @Test
    void openApiDocumentDescribesTheCoreDocumentedEndpoints() throws Exception {
        mockMvc.perform(get("/api/v1/docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("DocuMind API"))
                .andExpect(jsonPath("$.paths['/api/v1/documents']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/documents/{id}']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/search']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/chat']").exists());
    }
}
