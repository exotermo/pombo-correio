package io.messager.core.infrastructure.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/** One access-log line per request. Path only — never query string, headers or bodies (may carry secrets). */
final class RequestLogger {
    private static final Logger log = LoggerFactory.getLogger("http.access");

    private RequestLogger() { }

    /** Route template (e.g. /api/v1/channels/{channelId}) so ids never become metric/log cardinality. */
    static String endpoint(HttpServletRequest request) {
        Object pattern = request.getAttribute(org.springframework.web.servlet.HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return pattern == null ? "unmatched" : pattern.toString();
    }

    static void log(HttpServletRequest request, HttpServletResponse response, String endpoint, long durationMs) {
        String path = request.getRequestURI();
        if (path.startsWith("/actuator/health") || path.startsWith("/actuator/prometheus")) return;
        MDC.put("endpoint", request.getMethod() + " " + endpoint);
        MDC.put("status", Integer.toString(response.getStatus()));
        MDC.put("duration_ms", Long.toString(durationMs));
        try {
            log.info("request completed");
        } finally {
            MDC.remove("endpoint"); MDC.remove("status"); MDC.remove("duration_ms");
        }
    }
}
