package io.messager.core.infrastructure.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * /actuator/prometheus is only served to a scraper presenting {@code Authorization: Bearer $MESSAGING_METRICS_TOKEN}. With no
 * token configured the endpoint does not exist (404), so metrics are never exposed by accident.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
class MetricsTokenFilter extends OncePerRequestFilter {
    private final byte[] token;

    MetricsTokenFilter(@Value("${messaging.metrics.token:}") String token) { this.token = token.getBytes(StandardCharsets.UTF_8); }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) { return !request.getRequestURI().startsWith("/actuator/prometheus"); }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        if (token.length == 0) { response.sendError(404); return; }
        String header = request.getHeader("Authorization");
        byte[] presented = header != null && header.regionMatches(true, 0, "Bearer ", 0, 7) ? header.substring(7).trim().getBytes(StandardCharsets.UTF_8) : new byte[0];
        if (!MessageDigest.isEqual(token, presented)) {
            response.setHeader("WWW-Authenticate", "Bearer");
            response.setStatus(401);
            return;
        }
        // The scrape token is not a JWT: hide it from the resource server so it does not try (and fail) to parse it.
        chain.doFilter(new jakarta.servlet.http.HttpServletRequestWrapper(request) {
            @Override public String getHeader(String name) { return "Authorization".equalsIgnoreCase(name) ? null : super.getHeader(name); }
            @Override public java.util.Enumeration<String> getHeaders(String name) { return "Authorization".equalsIgnoreCase(name) ? java.util.Collections.emptyEnumeration() : super.getHeaders(name); }
        }, response);
    }
}
