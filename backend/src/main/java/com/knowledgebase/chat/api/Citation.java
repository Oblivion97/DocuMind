package com.knowledgebase.chat.api;

import java.util.UUID;

public record Citation(UUID documentId, String documentName, Integer pageNumber, UUID chunkId) {}
