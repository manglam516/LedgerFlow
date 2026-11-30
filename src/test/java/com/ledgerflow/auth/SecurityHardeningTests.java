package com.ledgerflow.auth;

import com.ledgerflow.PostgresIntegrationTest;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import java.security.SecureRandom;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.mock.env.MockEnvironment;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "ledgerflow.security.rate-refresh=1",
        "ledgerflow.security.rate-payment=1",
        "ledgerflow.monitoring.token=disposable-monitoring-test-value-only"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class SecurityHardeningTests extends PostgresIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JsonMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired MeterRegistry meters;
    @Autowired JwtEncoder encoder;
    @Autowired PasswordEncoder passwords;

    @Test
    void fixedWindowExpiresAndBoundsDistinctKeys() {
        var clock = new AtomicLong();
        var buckets = new RequestLimits.Buckets(2, 1, Duration.ofSeconds(3), clock::get);
        assertThat(buckets.retryAfter("first")).isZero();
        assertThat(buckets.retryAfter("second")).isEqualTo(3);
        assertThat(buckets.retryAfter("first")).isZero();
        clock.set(Duration.ofMillis(2_900).toNanos());
        assertThat(buckets.retryAfter("first")).isOne();
        clock.set(Duration.ofSeconds(3).toNanos());
        assertThat(buckets.retryAfter("second")).isZero();
    }

    @Test
    void concurrentDistinctKeysCannotExceedBucketCapacity() throws Exception {
        var clock = new AtomicLong();
        var buckets = new RequestLimits.Buckets(2, 4, Duration.ofSeconds(3), clock::get);
        try (var workers = Executors.newFixedThreadPool(8)) {
            List<Callable<Long>> attempts = IntStream.range(0, 48)
                    .mapToObj(i -> (Callable<Long>) () -> buckets.retryAfter("peer-" + i)).toList();
            var outcomes = workers.invokeAll(attempts, 5, TimeUnit.SECONDS);
            int admitted = 0;
            for (var outcome : outcomes) {
                long delay = outcome.get();
                if (delay == 0) admitted++;
                else assertThat(delay).isEqualTo(3);
            }
            assertThat(admitted).isEqualTo(4);
        }
        clock.set(Duration.ofSeconds(3).toNanos());
        assertThat(buckets.retryAfter("new-peer")).isZero();
    }

    @Test
    void rejectsLongAndFutureDatedJWTsAndHonorsBcryptCost() throws Exception {
        Instant now = Instant.now();
        assertUnauthorized(encoder, now, now.plusSeconds(901));
        assertUnauthorized(encoder, now.plusSeconds(60), now.plusSeconds(120));
        var differentKey = new byte[32];
        new SecureRandom().nextBytes(differentKey);
        assertUnauthorized(new SecurityConfig().jwtEncoder(new SecretKeySpec(differentKey, "HmacSHA256")),
                now, now.plusSeconds(60));
        String hash = passwords.encode("disposable-password-fixture");
        assertThat(hash).startsWith("$2a$10$");
        assertThat(new SecurityConfig().passwordEncoder(12).matches("disposable-password-fixture", hash)).isTrue();
    }

    private void assertUnauthorized(JwtEncoder signingEncoder, Instant issuedAt, Instant expiresAt) throws Exception {
        var claims = JwtClaimsSet.builder().issuer(JwtService.ISSUER).subject(UUID.randomUUID().toString())
                .issuedAt(issuedAt).expiresAt(expiresAt).claim(JwtService.ROLE_CLAIM, "USER").build();
        String token = signingEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
        mvc.perform(get("/api/v1/users/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized()).andExpect(header().string("WWW-Authenticate", "Bearer"));
    }

    @Test
    void productionRequiresTlsSecureCookiesAndValidatedSchema() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        var signingKey = new SecretKeySpec(key, "HmacSHA256");
        var settings = new MockEnvironment()
                .withProperty("ledgerflow.auth.browser-origin", "https://wallet.example.test")
                .withProperty("ledgerflow.auth.cookie-secure", "true")
                .withProperty("server.address", "127.0.0.1")
                .withProperty("server.forward-headers-strategy", "none")
                .withProperty("spring.jpa.hibernate.ddl-auto", "validate")
                .withProperty("spring.flyway.enabled", "true")
                .withProperty("spring.datasource.url", "jdbc:postgresql://db.example.test/test?sslmode=verify-full")
                .withProperty("spring.datasource.username", "test-user")
                .withProperty("spring.datasource.password", "disposable-fixture-only");
        assertThatCode(() -> ProductionSecurity.validate(settings, signingKey)).doesNotThrowAnyException();
        settings.setProperty("ledgerflow.auth.cookie-secure", "false");
        assertThatThrownBy(() -> ProductionSecurity.validate(settings, signingKey))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Secure cookies");
        settings.setProperty("ledgerflow.auth.cookie-secure", "true");
        settings.setProperty("server.address", "0.0.0.0");
        assertThatThrownBy(() -> ProductionSecurity.validate(settings, signingKey))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("native TLS");
        settings.setProperty("server.address", "127.0.0.1");
        settings.setProperty("spring.datasource.url",
                "jdbc:postgresql://db.example.test/test?sslmode=verify-full&sslmode=disable");
        assertThatThrownBy(() -> ProductionSecurity.validate(settings, signingKey))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("certificate-verified database TLS");
    }

    @Test
    @Transactional
    void cleanupDeletesExpiredFamilyAndKeepsUnexpiredReuseEvidence() {
        UUID user = UUID.randomUUID();
        UUID expired = UUID.randomUUID();
        UUID active = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, name, email, password_hash) VALUES (?, 'Fixture', ?, 'fixture')",
                user, user + "@example.test");
        jdbc.update("""
                INSERT INTO refresh_session_families (id, user_id, created_at, expires_at)
                VALUES (?, ?, now() - interval '2 days', now() - interval '1 day'),
                       (?, ?, now() - interval '2 days', now() + interval '1 day')
                """, expired, user, active, user);
        jdbc.update("""
                INSERT INTO refresh_session_tokens (token_hash, family_id, rotated_at)
                VALUES (decode(repeat('ab',32), 'hex'), ?, now()),
                       (decode(repeat('cd',32), 'hex'), ?, now())
                """, expired, active);
        new RefreshSessionCleanup(JdbcClient.create(jdbc), meters).purgeExpired();
        assertThat(jdbc.queryForList("SELECT id FROM refresh_session_families WHERE user_id = ?", UUID.class, user))
                .containsExactly(active);
        assertThat(jdbc.queryForList("SELECT family_id FROM refresh_session_tokens WHERE family_id IN (?, ?)",
                UUID.class, expired, active)).containsExactly(active);
    }

    @Test
    void ignoresCallerSuppliedForwardedIpWhenLimitingRefresh() throws Exception {
        mvc.perform(post("/api/v1/auth/refresh").header("X-LedgerFlow-Session", "1")
                        .header("X-Forwarded-For", "192.0.2.1"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/refresh").header("X-LedgerFlow-Session", "1")
                        .header("X-Forwarded-For", "192.0.2.2"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After")).andExpect(jsonPath("$.status").value(429));
    }

    @Test
    void restrictsMetricsAndReturnsOnlyProbeStatus() throws Exception {
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP")).andExpect(jsonPath("$.components").doesNotExist());
        mvc.perform(get("/actuator/health")).andExpect(status().isForbidden());
        mvc.perform(get("/actuator/prometheus")).andExpect(status().isForbidden());
        mvc.perform(get("/actuator/prometheus")
                        .header("Authorization", "Bearer disposable-monitoring-test-value-only"))
                .andExpect(status().isOk()).andExpect(content().string(containsString("jvm_memory")));
        mvc.perform(get("/actuator/env")
                        .header("Authorization", "Bearer disposable-monitoring-test-value-only"))
                .andExpect(status().isForbidden());
    }

    @Test
    void rejectsLargeBodiesAndSetsSecurityHeaders() throws Exception {
        mvc.perform(post("/api/v1/auth/register").secure(true).contentType(MediaType.APPLICATION_JSON)
                        .content("x".repeat(8193)))
                .andExpect(status().is(413))
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Security-Policy", containsString("frame-ancestors 'none'")))
                .andExpect(header().exists("Strict-Transport-Security"));
        mvc.perform(get("/api/v1/users/me").header("Authorization", "Bearer invalid"))
                .andExpect(status().isUnauthorized()).andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(header().doesNotExist("Strict-Transport-Security"));
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\": revealing-input"))
                .andExpect(status().isBadRequest()).andExpect(content().string(not(containsString("revealing-input"))));
    }

    @Test
    void throttledPaymentHasNoClaimAndOtherUserHasOwnBudget() throws Exception {
        String first = registerAndLogin();
        String second = registerAndLogin();
        String key = UUID.randomUUID().toString();
        pay(first, UUID.randomUUID().toString(), 201);
        pay(first, key, 429);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_records WHERE idempotency_key = ?",
                Integer.class, key)).isZero();
        pay(second, key, 201);
    }

    private void pay(String token, String key, int expected) throws Exception {
        mvc.perform(post("/api/v1/top-ups").contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + token).header("Idempotency-Key", key)
                        .content("{\"amountPaise\":1,\"currency\":\"INR\"}"))
                .andExpect(status().is(expected));
    }

    private String registerAndLogin() throws Exception {
        String email = UUID.randomUUID() + "@example.test";
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Security fixture\",\"email\":\"" + email
                                + "\",\"password\":\"a-test-password\"}"))
                .andExpect(status().isCreated());
        String login = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .header("X-LedgerFlow-Session", "1")
                        .content("{\"email\":\"" + email + "\",\"password\":\"a-test-password\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(login).get("accessToken").asText();
    }
}
