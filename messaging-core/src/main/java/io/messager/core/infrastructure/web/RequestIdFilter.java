package io.messager.core.infrastructure.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Runs before Spring Security so even 401/403 answers carry {@code X-Request-Id}. A client value
 * is propagated only if it is a well-formed UUID (bounded length, no control characters);
 * anything else is discarded and a fresh id generated.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestIdFilter extends OncePerRequestFilter {
    public static final String HEADER = "X-Request-Id";
    private static final Pattern UUID_FORMAT = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    static String resolve(String supplied) {
        if (supplied != null && supplied.length() == 36 && UUID_FORMAT.matcher(supplied).matches()) return supplied.toLowerCase();
        return UUID.randomUUID().toString();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String requestId = resolve(request.getHeader(HEADER));
        response.setHeader(HEADER, requestId);
        request.setAttribute(HEADER, requestId);
        RequestMetadata.set(new RequestMetadata.Snapshot(requestId, request.getRemoteAddr(), request.getMethod(),
            request.getRequestURI(), null, null, null));
        MDC.put("request_id", requestId);
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.clear();
            RequestMetadata.clear();
        }
    }
}
