package com.knowledgebase.processing.infrastructure;

import com.knowledgebase.processing.domain.Job;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface JobRepository extends JpaRepository<Job, UUID> {
    List<Job> findByDocumentId(UUID documentId);
    Optional<Job> findFirstByStatusOrderByCreatedAtAsc(String status);
    long countByStatus(String status);
    List<Job> findByStatus(String status);
}
