package com.knowledgebase.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * apiKey is deliberately unvalidated (blank is a legitimate value for backends like Ollama
 * that ignore the Authorization header entirely) — only apiBase/model are required, since a
 * blank endpoint or model name fails every chat request in a way that's confusing to debug
 * versus refusing to start.
 */
@ConfigurationProperties(prefix = "documind.llm")
@Validated
public class LlmProperties {

    @NotBlank(message = "documind.llm.api-base must not be blank")
    private String apiBase;

    private String apiKey;

    @NotBlank(message = "documind.llm.model must not be blank")
    private String model;

    public String getApiBase() { return apiBase; }
    public void setApiBase(String apiBase) { this.apiBase = apiBase; }

    public String getApiKey() { return apiKey; }
    public void setApiKey(String apiKey) { this.apiKey = apiKey; }

    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }
}
