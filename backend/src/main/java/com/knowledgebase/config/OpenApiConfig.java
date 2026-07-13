package com.knowledgebase.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI documindOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("DocuMind API")
                        .description("Document ingestion, hybrid search, and AI chat-with-citations API")
                        .version("v1"));
    }
}
