package com.ledgerflow.auth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.WebUtils;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

@Component
class SessionCookiePolicy {
    static final String AUTH_PATH = "/api/v1/auth";
    static final String SESSION_HEADER = "X-LedgerFlow-Session";

    private final String origin;
    private final boolean secure;
    private final String cookieName;

    SessionCookiePolicy(@Value("${ledgerflow.auth.browser-origin}") String origin,
                        @Value("${ledgerflow.auth.cookie-secure}") boolean secure) {
        URI uri;
        try {
            uri = URI.create(origin);
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("Invalid browser origin");
        }
        boolean loopback = List.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost() == null ? "" : uri.getHost());
        if (uri.getHost() == null || uri.getUserInfo() != null || !uri.getRawPath().isEmpty()
                || uri.getRawQuery() != null || uri.getRawFragment() != null
                || !("https".equals(uri.getScheme()) || (loopback && "http".equals(uri.getScheme())))
                || (!secure && !loopback)) {
            throw new IllegalArgumentException("Configure an HTTPS browser origin, or a loopback origin for local development");
        }
        this.origin = origin;
        this.secure = secure;
        this.cookieName = secure ? "__Secure-ledgerflow-refresh" : "ledgerflow-refresh";
    }

    void requireSessionRequest(HttpServletRequest request) {
        String requestOrigin = request.getHeader(HttpHeaders.ORIGIN);
        if (!"1".equals(request.getHeader(SESSION_HEADER))
                || (requestOrigin != null && !origin.equals(requestOrigin))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Invalid session request");
        }
    }

    String read(HttpServletRequest request) {
        var cookie = WebUtils.getCookie(request, cookieName);
        return cookie == null ? null : cookie.getValue();
    }

    ResponseCookie set(RefreshSessionService.Issued issued) {
        Duration remaining = Duration.between(Instant.now(), issued.expiresAt());
        long seconds = remaining.isNegative() ? 0 : remaining.getSeconds() + (remaining.getNano() == 0 ? 0 : 1);
        return cookie(issued.cookie(), seconds);
    }

    ResponseCookie clear() {
        return cookie("", 0);
    }

    private ResponseCookie cookie(String value, long maxAge) {
        return ResponseCookie.from(cookieName, value).httpOnly(true).secure(secure)
                .sameSite("Strict").path(AUTH_PATH).maxAge(maxAge).build();
    }

    UrlBasedCorsConfigurationSource cors() {
        var config = new CorsConfiguration();
        config.setAllowedOrigins(List.of(origin));
        config.setAllowCredentials(true);
        config.setAllowedMethods(List.of("POST"));
        config.setExposedHeaders(List.of(HttpHeaders.RETRY_AFTER));
        config.setAllowedHeaders(List.of("Content-Type", SESSION_HEADER));
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration(AUTH_PATH + "/**", config);
        return source;
    }
}
