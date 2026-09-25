package io.messager.core.infrastructure.security;

import io.messager.core.application.AuditEventRepository;
import io.messager.core.domain.AuditEvent;
import io.messager.core.domain.TenantId;
import io.messager.core.infrastructure.metrics.OperationalMetrics;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;

/** Emits the platform error contract ({code,message}) for authentication/authorization failures. */
final class RestSecurityHandlers {
    private static final Logger log = LoggerFactory.getLogger(RestSecurityHandlers.class);

    private RestSecurityHandlers() { }

    static AuthenticationEntryPoint entryPoint() {
        return (HttpServletRequest request, HttpServletResponse response, AuthenticationException exception) -> {
            response.setHeader("WWW-Authenticate", "Bearer");
            write(response, 401, "unauthorized", "authentication is required");
        };
    }

    static AccessDeniedHandler accessDenied(AuditEventRepository audit, OperationalMetrics metrics) {
        return (request, response, exception) -> {
            recordDenied(request, audit);
            write(response, 403, "forbidden", "operation is not allowed");
        };
    }

    private static void recordDenied(HttpServletRequest request, AuditEventRepository audit) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken token)) return;
        Jwt jwt = token.getToken();
        try {
            TenantId tenant = new TenantId(UUID.fromString(jwt.getClaimAsString("tenant_id")));
            audit.append(AuditEvent.outcome(tenant, "ACCESS_DENIED", "ENDPOINT", request.getMethod() + " " + request.getRequestURI(),
                jwt.getSubject(), "Request denied by authorization rules", AuditEvent.DENIED, "insufficient permission"));
        } catch (RuntimeException ignored) {
            // Malformed/missing tenant claim or unknown tenant: nothing safe to attribute, still answer 403.
            log.debug("access denied without attributable tenant");
        }
    }

    static void write(HttpServletResponse response, int status, String code, String message) throws IOException {
        org.slf4j.MDC.put("error_code", code);
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}");
    }
}
