package com.knowledgebase.document.infrastructure;

import com.knowledgebase.document.domain.Page;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface PageRepository extends JpaRepository<Page, UUID> {
    List<Page> findByDocumentIdOrderByPageNumberAsc(UUID documentId);
}
