package io.messager.core.infrastructure.ratelimit;

import io.messager.core.infrastructure.web.RequestMetadata;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;

/** After authentication: per-tenant, per-integration and per-endpoint-class limits (keys come from the verified JWT only). */
public class AuthenticatedRateLimitFilter extends OncePerRequestFilter {
    private final RateLimitGuard guard;

    public AuthenticatedRateLimitFilter(RateLimitGuard guard) { this.guard = guard; }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        var meta = RequestMetadata.current().orElse(null);
        if (meta == null || meta.tenantId() == null) { chain.doFilter(request, response); return; }
        var p = guard.props();
        String tenant = meta.tenantId(), integration = meta.integrationId();
        if (!guard.permit(response, "tenant", tenant, p.tenantPerMinute())) return;
        if (integration != null && !guard.permit(response, "integration", integration, p.integrationPerMinute())) return;

        String path = request.getRequestURI(), method = request.getMethod();
        boolean write = !method.equals("GET") && !method.equals("HEAD") && !method.equals("OPTIONS");
        if (write) {
            if (path.equals("/api/v1/integrations/heartbeat")) {
                if (!guard.permit(response, "endpoint:heartbeat", integration == null ? tenant : integration, p.heartbeatPerMinute())) return;
            } else if (path.startsWith("/api/v1/integrations")) {
                if (!guard.permit(response, "endpoint:integration-admin", tenant, p.integrationAdminPerMinute())) return;
                if (path.endsWith("/rotate-secret") && !guard.permit(response, "endpoint:rotate-secret", tenant, Math.max(1, p.integrationAdminPerMinute() / 2))) return;
            } else if (path.startsWith("/api/v1/callbacks")) {
                if (!guard.permit(response, "endpoint:callbacks", tenant, p.callbacksPerMinute())) return;
            } else if (path.equals("/api/v1/messages")) {
                if (!guard.permit(response, "endpoint:messages", tenant, p.messagesPerMinute())) return;
                if (integration != null && !guard.permit(response, "endpoint:messages-integration", integration, p.messagesPerMinute())) return;
            } else if (path.equals("/api/v1/dashboard-auth/invitations") || path.equals("/api/v1/dashboard-users/invite")) {
                if (!guard.permit(response, "endpoint:invite", tenant, p.invitePerMinute())) return;
            }
        }
        chain.doFilter(request, response);
    }
}
