package com.ledgerflow.auth;

import com.ledgerflow.observability.RequestAudit;
import com.ledgerflow.user.Role;
import jakarta.servlet.Filter;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;

@Configuration(proxyBeanMethods = false)
class SecurityConfig {
    @Bean
    @Order(1)
    SecurityFilterChain monitoringFilterChain(HttpSecurity http,
            @Value("${ledgerflow.monitoring.token}") String token) {
        if (!token.isEmpty() && !token.matches("[A-Za-z0-9_+/=-]{32,256}")) {
            throw new IllegalArgumentException("METRICS_TOKEN must be a randomly generated scrape credential");
        }
        byte[] expected = ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
        return http.securityMatcher("/actuator/**")
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .headers(SecurityConfig::headers)
                .authorizeHttpRequests(access -> access
                        .requestMatchers(HttpMethod.GET, "/actuator/health/liveness",
                                "/actuator/health/readiness").permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/prometheus")
                        .access((auth, context) -> {
                            String presented = context.getRequest().getHeader("Authorization");
                            return new AuthorizationDecision(!token.isEmpty() && presented != null
                                    && MessageDigest.isEqual(expected, presented.getBytes(StandardCharsets.UTF_8)));
                        })
                        .anyRequest().denyAll())
                .build();
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, SessionCookiePolicy cookies, RequestLimits limits) {
        var authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName(JwtService.ROLE_CLAIM);
        authorities.setAuthorityPrefix("ROLE_");
        var authentication = new JwtAuthenticationConverter();
        authentication.setJwtGrantedAuthoritiesConverter(authorities);

        return http
                // Cookie-authenticated session routes enforce the custom header and configured Origin.
                .cors(cors -> cors.configurationSource(cookies.cors()))
                .headers(SecurityConfig::headers)
                .addFilterBefore((Filter) (request, response, chain) -> {
                    if (SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken jwt) {
                        request.setAttribute(RequestAudit.ACTOR, jwt.getName());
                    }
                    chain.doFilter(request, response);
                }, AuthorizationFilter.class)
                .addFilterAfter(limits.filter(), AuthorizationFilter.class)
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(access -> access
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/register", "/api/v1/auth/login",
                                "/api/v1/auth/refresh", "/api/v1/auth/logout").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/top-ups", "/api/v1/transfers")
                        .hasAnyRole("USER", "ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/v1/transactions/{id}/reverse").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/v1/transactions", "/api/v1/transactions/{id}",
                                "/api/v1/users/me",
                                "/api/v1/wallets/me", "/api/v1/wallets/me/balance").hasAnyRole("USER", "ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/v1/admin/**").hasRole("ADMIN")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(resource -> resource
                        .authenticationEntryPoint((request, response, error) -> {
                            response.setHeader("WWW-Authenticate", "Bearer");
                            response.setStatus(401);
                        })
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(authentication)))
                .build();
    }

    private static void headers(HeadersConfigurer<HttpSecurity> headers) {
        headers.contentSecurityPolicy(csp -> csp.policyDirectives(
                "default-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'"));
        headers.frameOptions(frame -> frame.deny());
        headers.httpStrictTransportSecurity(hsts -> hsts.includeSubDomains(false));
    }

    @Bean
    PasswordEncoder passwordEncoder(@Value("${ledgerflow.auth.bcrypt-strength}") int strength) {
        if (strength < 10 || strength > 14) {
            throw new IllegalArgumentException("BCRYPT_STRENGTH must be between 10 and 14");
        }
        return new BCryptPasswordEncoder(strength);
    }

    @Bean
    SecretKey jwtSigningKey(@Value("${ledgerflow.auth.jwt-secret}") String encodedKey) {
        byte[] key;
        try {
            key = Base64.getDecoder().decode(encodedKey);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("JWT_SECRET must be a Base64-encoded signing key");
        }
        if (key.length < 32) {
            throw new IllegalArgumentException("JWT_SECRET must encode at least 32 bytes");
        }
        return new SecretKeySpec(key, "HmacSHA256");
    }

    @Bean
    JwtEncoder jwtEncoder(SecretKey jwtSigningKey) {
        return NimbusJwtEncoder.withSecretKey(jwtSigningKey).algorithm(MacAlgorithm.HS256).build();
    }

    @Bean
    JwtDecoder jwtDecoder(SecretKey jwtSigningKey) {
        var decoder = NimbusJwtDecoder.withSecretKey(jwtSigningKey).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                new JwtIssuerValidator(JwtService.ISSUER),
                new JwtTimestampValidator(Duration.ZERO),
                new JwtClaimValidator<>("exp", Objects::nonNull),
                new JwtClaimValidator<>("iat", Objects::nonNull),
                jwt -> {
                    var issued = jwt.getIssuedAt();
                    var expires = jwt.getExpiresAt();
                    if (issued != null && expires != null && !issued.isAfter(Instant.now())
                            && expires.isAfter(issued) && !expires.isAfter(issued.plus(Duration.ofMinutes(15)))) {
                        return OAuth2TokenValidatorResult.success();
                    }
                    return OAuth2TokenValidatorResult.failure(
                            new OAuth2Error("invalid_token"));
                },
                new JwtClaimValidator<String>("sub", SecurityConfig::isUserId),
                new JwtClaimValidator<String>(JwtService.ROLE_CLAIM,
                        role -> Role.USER.name().equals(role) || Role.ADMIN.name().equals(role))
        ));
        return decoder;
    }

    private static boolean isUserId(String subject) {
        if (subject == null) {
            return false;
        }
        try {
            return UUID.fromString(subject).toString().equals(subject);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }
}
