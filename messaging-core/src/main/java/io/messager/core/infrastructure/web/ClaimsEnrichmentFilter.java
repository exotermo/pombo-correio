package io.messager.core.infrastructure.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.MDC;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

/** After bearer authentication: exposes tenant/integration/actor to logs and audit enrichment. */
public class ClaimsEnrichmentFilter extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken token) {
            var jwt = token.getToken();
            String tenant = jwt.getClaimAsString("tenant_id");
            String integration = jwt.getClaimAsString("integration_id");
            RequestMetadata.authenticated(tenant, integration, jwt.getSubject());
            if (tenant != null) MDC.put("tenant_id", tenant);
            if (integration != null) MDC.put("integration_id", integration);
        }
        chain.doFilter(request, response);
    }
}
