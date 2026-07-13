package com.knowledgebase.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Fail-fast config validation (spec 9.6): a missing/blank storage path or embedder URL is a
 * misconfiguration the app should refuse to start with, not fail mysteriously on the first
 * upload or search request. Validated at startup via JSR-303 — Spring Boot binds this bean
 * eagerly, so a violation here throws before the context finishes refreshing.
 */
@ConfigurationProperties(prefix = "documind")
@Validated
public class StorageProperties {

    @NotBlank(message = "documind.storage-path must not be blank")
    private String storagePath;

    @NotBlank(message = "documind.embedder-url must not be blank")
    private String embedderUrl;

    public String getStoragePath() { return storagePath; }
    public void setStoragePath(String storagePath) { this.storagePath = storagePath; }

    public String getEmbedderUrl() { return embedderUrl; }
    public void setEmbedderUrl(String embedderUrl) { this.embedderUrl = embedderUrl; }
}
