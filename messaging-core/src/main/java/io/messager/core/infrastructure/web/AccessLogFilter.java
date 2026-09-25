package io.messager.core.infrastructure.web;

import io.messager.core.infrastructure.metrics.OperationalMetrics;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * One access-log line and the HTTP metrics per request. Ordered right after Spring's server observation filter
 * (HIGHEST_PRECEDENCE + 1) so the tracing span is still current and trace_id/span_id are in the MDC.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
class AccessLogFilter extends OncePerRequestFilter {
    private final OperationalMetrics metrics;

    AccessLogFilter(OperationalMetrics metrics) { this.metrics = metrics; }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        long started = System.nanoTime();
        try {
            chain.doFilter(request, response);
        } finally {
            long elapsed = System.nanoTime() - started;
            String endpoint = RequestLogger.endpoint(request);
            metrics.httpRequest(request.getMethod(), endpoint, response.getStatus(), Duration.ofNanos(elapsed));
            RequestLogger.log(request, response, endpoint, elapsed / 1_000_000);
        }
    }
}
