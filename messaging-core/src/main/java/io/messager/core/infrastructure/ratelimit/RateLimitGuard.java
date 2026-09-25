package io.messager.core.infrastructure.ratelimit;

import io.messager.core.application.OperationalEvents;
import io.messager.core.application.RateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Shared helper for the two rate-limit filters: applies a limit and, when exceeded, writes the standard 429. */
@Component
public class RateLimitGuard {
    private static final Logger log = LoggerFactory.getLogger(RateLimitGuard.class);
    private static final Pattern SAFE = Pattern.compile("[^A-Za-z0-9._:@-]");

    private final RateLimiter limiter;
    private final RateLimitProperties props;
    private final OperationalEvents events;

    public RateLimitGuard(RateLimiter limiter, RateLimitProperties props, OperationalEvents events) { this.limiter = limiter; this.props = props; this.events = events; }

    public RateLimitProperties props() { return props; }
    public RateLimiter limiter() { return limiter; }

    /** @return true when the request may proceed; false after a 429 has been written. */
    public boolean permit(HttpServletResponse response, String scope, String subject, int limit) throws IOException {
        if (!props.enabled()) return true;
        String key = scope + ":" + SAFE.matcher(subject).replaceAll("_");
        var decision = limiter.tryAcquire(key, limit, Duration.ofSeconds(props.windowSeconds()));
        if (decision.allowed()) return true;
        events.rateLimited(scope.contains(":") ? scope.substring(0, scope.indexOf(':')) : scope);
        log.warn("rate limit exceeded for scope {}", scope);
        long retryAfter = Math.min(decision.retryAfterSeconds(), props.retryAfterSeconds());
        write429(response, Math.max(1, retryAfter));
        return false;
    }

    public static void write429(HttpServletResponse response, long retryAfterSeconds) throws IOException {
        response.setStatus(429);
        response.setHeader("Retry-After", Long.toString(retryAfterSeconds));
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"code\":\"rate_limited\",\"message\":\"too many requests\"}");
    }

    public static String clientIp(HttpServletRequest request) { return request.getRemoteAddr(); }
}
