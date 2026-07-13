package com.knowledgebase.search.api;

import java.util.UUID;

public record SearchResult(
        UUID documentId,
        String documentName,
        Integer version,
        Integer pageNumber,
        String snippet,
        UUID chunkId,
        String chunkText,
        double relevanceScore
) {}
