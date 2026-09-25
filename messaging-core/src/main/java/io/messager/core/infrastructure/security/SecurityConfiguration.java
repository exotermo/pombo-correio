package io.messager.core.infrastructure.security;

import java.nio.charset.StandardCharsets;
import java.util.List;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

// Same shape as llm-gateway's SecurityConfiguration (Hermes repo, ADR-010): a single HS256
// secret, self-issued here (see NimbusAccessTokenIssuer) rather than shared with another
// service, since this service is both the token issuer (POST /oauth/token) and the resource
// server for every other endpoint. /oauth/token and the tenant bootstrap endpoint are the only
// unauthenticated routes.
@Configuration
@EnableMethodSecurity
@EnableConfigurationProperties({JwtProperties.class, WhatsAppProperties.class})
class SecurityConfiguration {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, JwtAuthenticationConverter converter,
                                             CorsConfigurationSource corsConfigurationSource,
                                             io.messager.core.application.AuditEventRepository audit,
                                             io.messager.core.infrastructure.metrics.OperationalMetrics metrics,
                                             io.messager.core.infrastructure.ratelimit.RateLimitGuard rateLimitGuard) throws Exception {
        var entryPoint = RestSecurityHandlers.entryPoint();
        var denied = RestSecurityHandlers.accessDenied(audit, metrics);
        return http.csrf(csrf -> csrf.disable())
            .cors(cors -> cors.configurationSource(corsConfigurationSource))
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .exceptionHandling(handling -> handling.authenticationEntryPoint(entryPoint).accessDeniedHandler(denied))
            .authorizeHttpRequests(requests -> requests
                // /error must stay permitAll: a controller throwing ResponseStatusException makes the servlet
                // container forward to /error; blocking that forward would mask every error as a bare 401.
                // API documentation is intentionally public; Swagger only describes requests.
                .requestMatchers("/actuator/health/**", "/actuator/info", "/actuator/prometheus", "/oauth/token", "/api/v1/admin/**", "/internal/whatsapp/**", "/webhooks/twilio/**", "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html", "/error").permitAll()
                .requestMatchers(HttpMethod.POST,
                    "/api/v1/dashboard-auth/login", "/api/v1/dashboard-auth/activate",
                    "/api/v1/dashboard-auth/mfa/setup", "/api/v1/dashboard-auth/mfa/confirm",
                    "/api/v1/dashboard-auth/mfa/verify", "/api/v1/dashboard-auth/password-reset/request",
                    "/api/v1/dashboard-auth/password-reset/confirm", "/api/v1/dashboard-auth/refresh",
                    "/api/v1/dashboard-auth/logout").permitAll()
                // Machine identity endpoints: only an integration token, any scope.
                .requestMatchers(HttpMethod.GET, "/api/v1/integrations/me").access((a, c) -> integrationToken(a.get()))
                .requestMatchers(HttpMethod.POST, "/api/v1/integrations/heartbeat").access((a, c) -> integrationToken(a.get()))
                .requestMatchers(HttpMethod.GET, "/api/v1/dashboard-auth/me").access((a, c) -> dashboardToken(a.get()))
                .requestMatchers(HttpMethod.POST, "/api/v1/dashboard-auth/logout-all").access((a, c) -> dashboardToken(a.get()))
                .requestMatchers(HttpMethod.POST, "/api/v1/dashboard-auth/invitations").access((a, c) -> needs(a.get(), "users:manage", true))
                // Human user administration.
                .requestMatchers("/api/v1/dashboard-users", "/api/v1/dashboard-users/**").access((a, c) -> needs(a.get(), "users:manage", true))
                // Integration management is human-only (dashboard); technical tokens may still read.
                .requestMatchers(HttpMethod.GET, "/api/v1/integrations", "/api/v1/integrations/**").access((a, c) -> needs(a.get(), "integrations:read", false))
                .requestMatchers("/api/v1/integrations", "/api/v1/integrations/**").access((a, c) -> needs(a.get(), "integrations:manage", true))
                .requestMatchers(HttpMethod.GET, "/api/v1/channels", "/api/v1/channels/**").access((a, c) -> needs(a.get(), "channels:read", false))
                .requestMatchers("/api/v1/channels", "/api/v1/channels/**").access((a, c) -> needs(a.get(), "channels:manage", false))
                .requestMatchers(HttpMethod.GET, "/api/v1/contacts", "/api/v1/contacts/**").access((a, c) -> needs(a.get(), "contacts:read", false))
                .requestMatchers("/api/v1/contacts", "/api/v1/contacts/**").access((a, c) -> needs(a.get(), "contacts:manage", false))
                .requestMatchers(HttpMethod.GET, "/api/v1/groups", "/api/v1/groups/**").access((a, c) -> needs(a.get(), "groups:read", false))
                .requestMatchers("/api/v1/groups", "/api/v1/groups/**").access((a, c) -> needs(a.get(), "groups:manage", false))
                .requestMatchers(HttpMethod.GET, "/api/v1/messages", "/api/v1/messages/**").access((a, c) -> needs(a.get(), "messages:read", false))
                .requestMatchers("/api/v1/messages", "/api/v1/messages/**").access((a, c) -> needs(a.get(), "messages:send", false))
                .requestMatchers(HttpMethod.GET, "/api/v1/callbacks", "/api/v1/callbacks/**").access((a, c) -> needs(a.get(), "callbacks:read", false))
                .requestMatchers("/api/v1/callbacks", "/api/v1/callbacks/**").access((a, c) -> needs(a.get(), "callbacks:manage", false))
                .requestMatchers(HttpMethod.GET, "/api/v1/printers", "/api/v1/printers/**").access((a, c) -> needs(a.get(), "printers:read", false))
                .requestMatchers("/api/v1/printers", "/api/v1/printers/**").access((a, c) -> needs(a.get(), "printers:manage", false))
                .requestMatchers(HttpMethod.GET, "/api/v1/system/**").access((a, c) -> needs(a.get(), "system:read", true))
                .requestMatchers(HttpMethod.GET, "/api/v1/audit-events", "/api/v1/audit-events/**").access((a, c) -> needs(a.get(), "audit:read", false))
                // Anything else under /api/v1 that mutates state defaults to human OWNER/ADMIN only.
                .requestMatchers(HttpMethod.GET, "/api/v1/**").authenticated()
                .requestMatchers("/api/v1/**").access((a, c) -> needs(a.get(), "users:manage", true))
                .anyRequest().authenticated())
            .oauth2ResourceServer(oauth2 -> oauth2.jwt(jwt -> jwt.jwtAuthenticationConverter(converter))
                .authenticationEntryPoint(entryPoint).accessDeniedHandler(denied))
            .addFilterAfter(new io.messager.core.infrastructure.web.ClaimsEnrichmentFilter(),
                org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter.class)
            .addFilterAfter(new io.messager.core.infrastructure.ratelimit.AuthenticatedRateLimitFilter(rateLimitGuard),
                io.messager.core.infrastructure.web.ClaimsEnrichmentFilter.class)
            .build();
    }

    private static AuthorizationDecision needs(org.springframework.security.core.Authentication authentication, String permission, boolean dashboardOnly) {
        if (!(authentication instanceof JwtAuthenticationToken jwt)) return new AuthorizationDecision(false);
        if (dashboardOnly && !Permissions.isDashboard(jwt.getToken())) return new AuthorizationDecision(false);
        return new AuthorizationDecision(Permissions.allowed(jwt.getToken(), permission));
    }

    private static AuthorizationDecision integrationToken(org.springframework.security.core.Authentication authentication) {
        return new AuthorizationDecision(authentication instanceof JwtAuthenticationToken jwt && Permissions.isIntegration(jwt.getToken()));
    }

    private static AuthorizationDecision dashboardToken(org.springframework.security.core.Authentication authentication) {
        return new AuthorizationDecision(authentication instanceof JwtAuthenticationToken jwt && Permissions.isDashboard(jwt.getToken()));
    }

    @Bean
    JwtDecoder jwtDecoder(JwtProperties properties, DashboardSessions sessions) {
        var key = new SecretKeySpec(properties.secret().getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        var decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
            JwtValidators.createDefaultWithIssuer(properties.issuer()),
            new JwtClaimValidator<List<String>>("aud", audience -> audience != null && audience.contains(properties.audience())),
            new DashboardSessionValidator(sessions)));
        return decoder;
    }

    @Bean
    JwtAuthenticationConverter jwtAuthenticationConverter() {
        var converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(new JwtGrantedAuthoritiesConverter());
        return converter;
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    // The dashboard SPA (messager-dashboard, a separate origin/port) calls this API straight
    // from the browser — without this, every fetch fails with a CORS preflight rejection before
    // the request body (or even the Authorization header) is ever sent.
    @Bean
    CorsConfigurationSource corsConfigurationSource(
            @org.springframework.beans.factory.annotation.Value("${messaging.cors.allowed-origins:http://127.0.0.1:5175,http://localhost:5175,http://127.0.0.1:5173,http://localhost:5173}") List<String> allowedOrigins) {
        var configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(allowedOrigins);
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type", "X-Request-Id", "Idempotency-Key"));
        configuration.addAllowedHeader("X-Dashboard-Request");
        configuration.setExposedHeaders(List.of("X-Request-Id", "Retry-After", "Content-Disposition", "X-Total-Count", "X-Page", "X-Page-Size", "Idempotency-Replayed"));
        configuration.setAllowCredentials(true);
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }
}
