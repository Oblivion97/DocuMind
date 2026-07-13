package com.knowledgebase.document.domain;

import jakarta.persistence.*;
import java.util.UUID;

@Entity
@Table(name = "pages")
public class Page {

    @Id
    @GeneratedValue
    private UUID id;

    @Column(name = "document_id", nullable = false)
    private UUID documentId;

    @Column(name = "page_number", nullable = false)
    private Integer pageNumber;

    @Column(name = "ocr_required", nullable = false)
    private boolean ocrRequired = false;

    @Column(columnDefinition = "TEXT")
    private String text;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }

    public UUID getDocumentId() { return documentId; }
    public void setDocumentId(UUID documentId) { this.documentId = documentId; }

    public Integer getPageNumber() { return pageNumber; }
    public void setPageNumber(Integer pageNumber) { this.pageNumber = pageNumber; }

    public boolean isOcrRequired() { return ocrRequired; }
    public void setOcrRequired(boolean ocrRequired) { this.ocrRequired = ocrRequired; }

    public String getText() { return text; }
    public void setText(String text) { this.text = text; }
}
