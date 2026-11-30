package com.ledgerflow.observability;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class RequestAudit extends OncePerRequestFilter {
    private static final Logger LOG = LoggerFactory.getLogger(RequestAudit.class);
    private static final PathPatternRequestMatcher.Builder PATH = PathPatternRequestMatcher.withDefaults();
    private static final Map<String, RequestMatcher> ROUTES =
            Map.of(
                        "register", PATH.matcher(HttpMethod.POST, "/api/v1/auth/register"),
                        "login", PATH.matcher(HttpMethod.POST, "/api/v1/auth/login"),
                        "refresh", PATH.matcher(HttpMethod.POST, "/api/v1/auth/refresh"),
                        "logout", PATH.matcher(HttpMethod.POST, "/api/v1/auth/logout"),
                        "admin_read", PATH.matcher(HttpMethod.GET, "/api/v1/admin/**"),
                        "admin_reverse", PATH.matcher(HttpMethod.POST, "/api/v1/transactions/{id}/reverse"));
    public static final String ACTOR = RequestAudit.class.getName() + ".actor";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String requestId = UUID.randomUUID().toString();
        response.setHeader("X-Request-Id", requestId);
        try (var correlation = MDC.putCloseable("request_id", requestId)) {
            int status = 500;
            try {
                chain.doFilter(request, response);
                status = response.getStatus();
            } finally {
                String action = action(request);
                if (action != null || status == 401 || status == 403) {
                    var event = LOG.atInfo().addKeyValue("event", "security_audit")
                            .addKeyValue("action", action == null ? "access_denied" : action)
                            .addKeyValue("http_status", status);
                    if (request.getAttribute(ACTOR) instanceof String actor) {
                        event.addKeyValue("actor_id", actor);
                    }
                    event.log("Security audit");
                }
            }
        }
    }

    private static String action(HttpServletRequest request) {
        for (var route : ROUTES.entrySet()) {
            if (route.getValue().matches(request)) {
                return route.getKey();
            }
        }
        return null;
    }
}
