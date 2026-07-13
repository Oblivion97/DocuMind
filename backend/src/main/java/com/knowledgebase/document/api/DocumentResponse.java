package com.knowledgebase.document.api;

import com.knowledgebase.document.domain.Document;

import java.time.OffsetDateTime;
import java.util.UUID;

public record DocumentResponse(
        UUID id,
        String name,
        Integer version,
        String module,
        String category,
        OffsetDateTime uploadDate,
        String uploadedBy,
        String status,
        String language,
        Integer pageCount,
        String checksum
) {
    public static DocumentResponse from(Document d) {
        return new DocumentResponse(
                d.getId(), d.getName(), d.getVersion(), d.getModule(), d.getCategory(),
                d.getUploadDate(), d.getUploadedBy(), d.getStatus(), d.getLanguage(),
                d.getPageCount(), d.getChecksum()
        );
    }
}
