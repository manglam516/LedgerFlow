package com.ledgerflow.auth;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.LongSupplier;

@Component
class RequestLimits {
    private static final PathPatternRequestMatcher.Builder PATH = PathPatternRequestMatcher.withDefaults();
    private final MeterRegistry meters;
    private final int maxBodyBytes;
    private final RequestMatcher bodyRoutes = new OrRequestMatcher(
            PATH.matcher(HttpMethod.POST, "/api/v1/auth/**"),
            PATH.matcher(HttpMethod.POST, "/api/v1/top-ups"),
            PATH.matcher(HttpMethod.POST, "/api/v1/transfers"),
            PATH.matcher(HttpMethod.POST, "/api/v1/transactions/{id}/reverse"));
    private final List<Scope> scopes;

    RequestLimits(MeterRegistry meters,
                  @Value("${ledgerflow.security.max-body-bytes}") int maxBodyBytes,
                  @Value("${ledgerflow.security.rate-window}") Duration window,
                  @Value("${ledgerflow.security.rate-capacity}") int capacity,
                  @Value("${ledgerflow.security.rate-login}") int login,
                  @Value("${ledgerflow.security.rate-register}") int register,
                  @Value("${ledgerflow.security.rate-refresh}") int refresh,
                  @Value("${ledgerflow.security.rate-payment}") int payment,
                  @Value("${ledgerflow.security.rate-admin}") int admin) {
        if (maxBodyBytes < 1024 || maxBodyBytes > 65536) {
            throw new IllegalArgumentException("Request body limit must be 1–64 KiB");
        }
        this.meters = meters;
        this.maxBodyBytes = maxBodyBytes;
        this.scopes = List.of(
                new Scope("login", PATH.matcher(HttpMethod.POST, "/api/v1/auth/login"),
                        false, new Buckets(login, capacity, window, System::nanoTime)),
                new Scope("registration", PATH.matcher(HttpMethod.POST, "/api/v1/auth/register"),
                        false, new Buckets(register, capacity, window, System::nanoTime)),
                new Scope("refresh", PATH.matcher(HttpMethod.POST, "/api/v1/auth/refresh"),
                        false, new Buckets(refresh, capacity, window, System::nanoTime)),
                new Scope("payment", new OrRequestMatcher(PATH.matcher(HttpMethod.POST, "/api/v1/top-ups"),
                        PATH.matcher(HttpMethod.POST, "/api/v1/transfers"),
                        PATH.matcher(HttpMethod.POST, "/api/v1/transactions/{id}/reverse")),
                        true, new Buckets(payment, capacity, window, System::nanoTime)),
                new Scope("reconciliation", PATH.matcher(HttpMethod.GET, "/api/v1/admin/reconciliation"),
                        true, new Buckets(admin, capacity, window, System::nanoTime)));
    }

    OncePerRequestFilter filter() {
        return new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                            FilterChain chain) throws ServletException, IOException {
                for (Scope scope : scopes) {
                    if (!scope.matcher().matches(request)) {
                        continue;
                    }
                    var authentication = SecurityContextHolder.getContext().getAuthentication();
                    String key = scope.userScoped() && authentication instanceof JwtAuthenticationToken jwt
                            ? jwt.getName() : request.getRemoteAddr();
                    long retry = scope.buckets().retryAfter(key);
                    if (retry > 0) {
                        metrics(scope.name());
                        response.setHeader("Retry-After", Long.toString(retry));
                        reject(response, 429, "Too many requests");
                        return;
                    }
                    break;
                }
                if (!bodyRoutes.matches(request)) {
                    chain.doFilter(request, response);
                    return;
                }
                if (request.getContentLengthLong() > maxBodyBytes) {
                    reject(response, 413, "Request body is too large");
                    return;
                }
                byte[] body = request.getInputStream().readNBytes(maxBodyBytes + 1);
                if (body.length > maxBodyBytes) {
                    reject(response, 413, "Request body is too large");
                    return;
                }
                chain.doFilter(new BufferedBody(request, body), response);
            }
        };
    }

    private void metrics(String scope) {
        meters.counter("ledgerflow.security.rate_limited", "scope", scope).increment();
    }

    private static void reject(HttpServletResponse response, int status, String title) throws IOException {
        response.setStatus(status);
        response.setContentType("application/problem+json");
        response.getWriter().write("{\"status\":" + status + ",\"title\":\"" + title + "\"}");
    }

    private record Scope(String name, RequestMatcher matcher, boolean userScoped, Buckets buckets) {}

    static final class Buckets {
        private final int limit;
        private final int capacity;
        private final long window;
        private final LongSupplier clock;
        private final LinkedHashMap<String, Bucket> buckets = new LinkedHashMap<>();

        Buckets(int limit, int capacity, Duration window, LongSupplier clock) {
            if (limit < 1 || capacity < 1 || capacity > 100_000 || window.compareTo(Duration.ofSeconds(1)) < 0
                    || window.compareTo(Duration.ofHours(1)) > 0) {
                throw new IllegalArgumentException("Invalid rate limit, capacity or window");
            }
            this.limit = limit;
            this.capacity = capacity;
            this.window = window.toNanos();
            this.clock = clock;
        }

        synchronized long retryAfter(String key) {
            long now = clock.getAsLong();
            Iterator<Bucket> entries = buckets.values().iterator();
            while (entries.hasNext()) {
                if (entries.next().expires - now > 0) {
                    break;
                }
                entries.remove();
            }
            Bucket bucket = buckets.get(key);
            if (bucket == null) {
                if (buckets.size() == capacity) {
                    return seconds(buckets.firstEntry().getValue().expires - now);
                }
                bucket = new Bucket(now + window);
                buckets.put(key, bucket);
            }
            if (bucket.used == limit) {
                return seconds(bucket.expires - now);
            }
            bucket.used++;
            return 0;
        }

        private static long seconds(long nanos) {
            return (nanos + 999_999_999) / 1_000_000_000;
        }

        private static final class Bucket {
            private final long expires;
            private int used;

            Bucket(long expires) {
                this.expires = expires;
            }
        }
    }

    private static final class BufferedBody extends HttpServletRequestWrapper {
        private final ServletInputStream input;

        BufferedBody(HttpServletRequest request, byte[] bytes) {
            super(request);
            var body = new ByteArrayInputStream(bytes);
            input = new ServletInputStream() {
                @Override public int read() { return body.read(); }
                @Override public int read(byte[] data, int offset, int length) { return body.read(data, offset, length); }
                @Override public boolean isFinished() { return body.available() == 0; }
                @Override public boolean isReady() { return true; }
                @Override public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException("Only synchronous request bodies are supported");
                }
            };
        }

        @Override public ServletInputStream getInputStream() { return input; }
        @Override public BufferedReader getReader() {
            String encoding = getCharacterEncoding();
            var charset = encoding == null ? StandardCharsets.UTF_8 : java.nio.charset.Charset.forName(encoding);
            return new BufferedReader(new InputStreamReader(input, charset));
        }
    }
}
