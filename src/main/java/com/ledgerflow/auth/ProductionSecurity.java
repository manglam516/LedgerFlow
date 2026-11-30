package com.ledgerflow.auth;

import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.util.HashSet;
import java.util.List;

@Component
@Profile("prod")
class ProductionSecurity {
    ProductionSecurity(Environment settings, SecretKey signingKey) {
        validate(settings, signingKey);
    }

    static void validate(Environment settings, SecretKey signingKey) {
        String origin = settings.getRequiredProperty("ledgerflow.auth.browser-origin");
        if (!origin.startsWith("https://")
                || !settings.getProperty("ledgerflow.auth.cookie-secure", Boolean.class, false)) {
            throw new IllegalStateException("Production requires an HTTPS browser origin and Secure cookies");
        }
        String bind = settings.getProperty("server.address", "");
        if (!settings.getProperty("server.ssl.enabled", Boolean.class, false)
                && !List.of("127.0.0.1", "::1", "[::1]").contains(bind)) {
            throw new IllegalStateException("Production requires native TLS or a loopback listener behind a TLS proxy");
        }
        if (!"none".equals(settings.getProperty("server.forward-headers-strategy"))
                || !"validate".equals(settings.getProperty("spring.jpa.hibernate.ddl-auto"))
                || !settings.getProperty("spring.flyway.enabled", Boolean.class, false)) {
            throw new IllegalStateException("Production requires Flyway, schema validation and ignored forwarded headers");
        }
        String db = settings.getRequiredProperty("spring.datasource.url");
        if (!verifiedDatabaseUrl(db)
                || settings.getRequiredProperty("spring.datasource.username").isBlank()
                || settings.getRequiredProperty("spring.datasource.password").isBlank()) {
            throw new IllegalStateException("Production requires PostgreSQL credentials and certificate-verified database TLS");
        }
        var distinct = new HashSet<Byte>();
        for (byte value : signingKey.getEncoded()) {
            distinct.add(value);
        }
        if (distinct.size() < 16) {
            throw new IllegalStateException("Production requires a randomly generated JWT signing key");
        }
    }

    private static boolean verifiedDatabaseUrl(String url) {
        String[] parts = url.split("\\?", 2);
        if (parts.length != 2 || !parts[0].startsWith("jdbc:postgresql://") || parts[0].contains("@")) {
            return false;
        }
        var names = new HashSet<String>();
        for (String option : parts[1].split("&")) {
            int separator = option.indexOf('=');
            if (separator < 1) {
                return false;
            }
            String name = option.substring(0, separator);
            if (!List.of("sslmode", "sslrootcert", "sslcert", "sslkey", "connectTimeout",
                    "socketTimeout", "tcpKeepAlive").contains(name) || !names.add(name)
                    || ("sslmode".equals(name) && !"sslmode=verify-full".equals(option))) {
                return false;
            }
        }
        return names.contains("sslmode");
    }
}
