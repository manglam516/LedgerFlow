package com.ledgerflow.auth;

import com.ledgerflow.user.User;
import com.ledgerflow.user.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
class RefreshSessionService {
    record Issued(TokenResponse access, String cookie, Instant expiresAt) {
        @Override
        public String toString() {
            return "Issued";
        }
    }

    private record Family(UUID id, UUID userId, Instant expiresAt, boolean revoked) {}

    private static final Pattern TOKEN_FORMAT = Pattern.compile("[A-Za-z0-9_-]{43}");
    private final SecureRandom random = new SecureRandom();
    private final JdbcClient jdbc;
    private final UserRepository users;
    private final JwtService jwt;
    private final Duration lifetime;

    RefreshSessionService(JdbcClient jdbc, UserRepository users, JwtService jwt,
                          @Value("${ledgerflow.auth.refresh-ttl}") Duration lifetime) {
        if (lifetime.compareTo(Duration.ofSeconds(1)) < 0 || lifetime.compareTo(Duration.ofDays(90)) > 0) {
            throw new IllegalArgumentException("REFRESH_TTL must be between one second and 90 days");
        }
        this.jdbc = jdbc;
        this.users = users;
        this.jwt = jwt;
        this.lifetime = lifetime;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Issued open(User user, String previous) {
        revoke(previous);
        UUID familyId = UUID.randomUUID();
        Instant now = Instant.now();
        Instant expires = now.plus(lifetime);
        jdbc.sql("""
                INSERT INTO public.refresh_session_families (id, user_id, created_at, expires_at)
                VALUES (:id, :userId, :created, :expires)
                """).param("id", familyId).param("userId", user.getId())
                .param("created", now.atOffset(ZoneOffset.UTC)).param("expires", expires.atOffset(ZoneOffset.UTC))
                .update();
        return issue(user, familyId, expires);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Issued rotate(String token) {
        byte[] digest = digest(token);
        Family family = lockFamily(digest);
        if (family == null || family.revoked()) {
            return null;
        }
        if (!family.expiresAt().isAfter(Instant.now())) {
            return null;
        }
        // Read after taking the family lock so a concurrent rotation's committed marker is visible.
        int consumed = jdbc.sql("""
                UPDATE public.refresh_session_tokens SET rotated_at = clock_timestamp()
                WHERE token_hash = :hash AND rotated_at IS NULL
                """).param("hash", digest).update();
        if (consumed == 0) {
            revokeFamily(family.id());
            return null; // Commit the revocation before the controller returns 401.
        }
        var user = users.findById(family.userId()).orElseThrow();
        return issue(user, family.id(), family.expiresAt());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void revoke(String token) {
        Family family = lockFamily(digest(token));
        if (family != null && !family.revoked()) {
            revokeFamily(family.id());
        }
    }

    private Family lockFamily(byte[] digest) {
        if (digest == null) {
            return null;
        }
        return jdbc.sql("""
                SELECT f.id, f.user_id, f.expires_at, f.revoked_at IS NOT NULL AS revoked
                FROM public.refresh_session_families f
                JOIN public.refresh_session_tokens t ON t.family_id = f.id
                WHERE t.token_hash = :hash FOR NO KEY UPDATE OF f
                """).param("hash", digest)
                .query((row, index) -> new Family(row.getObject("id", UUID.class),
                        row.getObject("user_id", UUID.class),
                        row.getObject("expires_at", OffsetDateTime.class).toInstant(), row.getBoolean("revoked")))
                .optional().orElse(null);
    }

    private void revokeFamily(UUID id) {
        jdbc.sql("UPDATE public.refresh_session_families SET revoked_at = clock_timestamp() WHERE id = :id")
                .param("id", id).update();
    }

    private Issued issue(User user, UUID familyId, Instant expiration) {
        byte[] entropy = new byte[32];
        random.nextBytes(entropy);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
        jdbc.sql("INSERT INTO public.refresh_session_tokens (token_hash, family_id) VALUES (:hash, :family)")
                .param("hash", digest(token)).param("family", familyId).update();
        return new Issued(jwt.issue(user), token, expiration);
    }

    private static byte[] digest(String token) {
        if (token == null || !TOKEN_FORMAT.matcher(token).matches()) {
            return null;
        }
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 unavailable", error);
        }
    }
}
