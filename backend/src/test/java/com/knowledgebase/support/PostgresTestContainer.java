package com.knowledgebase.support;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Shared pgvector-capable Postgres container for integration tests. A single static container
 * is reused across test classes (Testcontainers' JVM-lifecycle "singleton container" pattern) —
 * spinning up a fresh container per class would make the suite slow without adding isolation,
 * since Flyway re-migrates a clean schema for each Spring context anyway.
 */
public final class PostgresTestContainer {

    private static final PostgreSQLContainer<?> CONTAINER =
            new PostgreSQLContainer<>("pgvector/pgvector:pg16")
                    .withDatabaseName("knowledgebase_test")
                    .withUsername("kb_user")
                    .withPassword("kb_password");

    static {
        CONTAINER.start();
    }

    private PostgresTestContainer() {
    }

    public static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", CONTAINER::getJdbcUrl);
        registry.add("spring.datasource.username", CONTAINER::getUsername);
        registry.add("spring.datasource.password", CONTAINER::getPassword);
    }
}
