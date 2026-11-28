package com.ledgerflow.auth;

import com.ledgerflow.user.User;
import com.ledgerflow.user.UserResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Service
class JwtService {
    static final String ISSUER = "ledgerflow";
    static final String ROLE_CLAIM = "role";

    private final JwtEncoder encoder;
    private final Duration ttl;

    JwtService(JwtEncoder encoder, @Value("${ledgerflow.auth.jwt-ttl}") Duration ttl) {
        if (ttl.getSeconds() < 1 || ttl.getNano() != 0 || ttl.compareTo(Duration.ofMinutes(15)) > 0) {
            throw new IllegalArgumentException("JWT_TTL must be a whole-second duration between one second and 15 minutes");
        }
        this.encoder = encoder;
        this.ttl = ttl;
    }

    TokenResponse issue(User user) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(ISSUER)
                .subject(user.getId().toString())
                .id(UUID.randomUUID().toString())
                .issuedAt(now)
                .expiresAt(now.plus(ttl))
                .claim(ROLE_CLAIM, user.getRole().name())
                .build();
        var headers = JwsHeader.with(MacAlgorithm.HS256).build();
        String token = encoder.encode(JwtEncoderParameters.from(headers, claims)).getTokenValue();
        return new TokenResponse(token, "Bearer", ttl.getSeconds(), UserResponse.from(user));
    }
}
