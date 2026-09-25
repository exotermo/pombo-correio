package io.messager.core.infrastructure.ratelimit;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Runs before authentication: throttles by IP, and additionally protects the credential-guessing surfaces
 * (/oauth/token by IP and client_id, human login, password reset, activation, admin bootstrap).
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class IpRateLimitFilter extends OncePerRequestFilter {
    private final RateLimitGuard guard;

    public IpRateLimitFilter(RateLimitGuard guard) { this.guard = guard; }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getRequestURI().startsWith("/actuator/health");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        var p = guard.props();
        String ip = RateLimitGuard.clientIp(request), path = request.getRequestURI();
        boolean post = request.getMethod().equals("POST");
        if (!guard.permit(response, "ip", ip, p.ipPerMinute())) return;
        if (post && path.equals("/oauth/token")) {
            if (!guard.permit(response, "ip:oauth", ip, p.oauthTokenPerMinute())) return;
            // The client id is unverified input, so it is always combined with the caller's IP: someone else's traffic can never
            // exhaust a legitimate client's budget (that would be a lockout attack); the per-IP limit above bounds guessing.
            String clientId = basicClientId(request);
            if (clientId != null && !guard.permit(response, "client_id", clientId + "@" + ip, p.oauthTokenPerMinute())) return;
        } else if (post && (path.equals("/api/v1/dashboard-auth/login") || path.startsWith("/api/v1/dashboard-auth/mfa/") || path.equals("/api/v1/dashboard-auth/activate"))) {
            if (!guard.permit(response, "ip:login", ip, p.loginPerMinute())) return;
        } else if (post && path.startsWith("/api/v1/dashboard-auth/password-reset/")) {
            if (!guard.permit(response, "ip:reset", ip, p.passwordResetPerMinute())) return;
        } else if (path.startsWith("/api/v1/admin/")) {
            if (!guard.permit(response, "ip:admin", ip, p.adminPerMinute())) return;
        }
        chain.doFilter(request, response);
    }

    /** Only the (unverified) client id half of Basic credentials is used as a limiter key; the secret is never touched. */
    static String basicClientId(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.regionMatches(true, 0, "Basic ", 0, 6)) return null;
        try {
            String decoded = new String(Base64.getDecoder().decode(header.substring(6).trim()), StandardCharsets.UTF_8);
            int colon = decoded.indexOf(':');
            String id = colon < 0 ? decoded : decoded.substring(0, colon);
            return id.isBlank() || id.length() > 200 ? null : id;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
