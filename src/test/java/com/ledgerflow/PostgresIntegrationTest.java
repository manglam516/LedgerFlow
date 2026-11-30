package com.ledgerflow;

import java.security.SecureRandom;
import java.util.Base64;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

public abstract class PostgresIntegrationTest {
    // Spring caches contexts across test classes, so the database shares the JVM's lifetime.
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17")
            .withDatabaseName("ledgerflow_it");
    private static final String SIGNING_KEY = signingKey();

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void isolatedProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.flyway.url", POSTGRES::getJdbcUrl);
        registry.add("spring.flyway.user", POSTGRES::getUsername);
        registry.add("spring.flyway.password", POSTGRES::getPassword);
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.show-sql", () -> false);
        registry.add("ledgerflow.auth.jwt-secret", () -> SIGNING_KEY);
        registry.add("ledgerflow.auth.jwt-ttl", () -> "PT15M");
        registry.add("ledgerflow.auth.refresh-ttl", () -> "P7D");
        registry.add("ledgerflow.auth.cookie-secure", () -> true);
        registry.add("ledgerflow.auth.browser-origin", () -> "http://localhost:5173");
        registry.add("ledgerflow.reconciliation.enabled", () -> false);
    }

    private static String signingKey() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }
}
