package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.messager.core.application.TenantRepository;
import io.messager.core.domain.Tenant;
import io.messager.core.domain.TenantId;
import io.messager.core.infrastructure.security.DashboardMailer;
import io.messager.core.infrastructure.security.DashboardTotp;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.http.*;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("mock-whatsapp")
@Testcontainers
@TestPropertySource(properties={
    "messaging.jwt.secret=test-secret-at-least-32-bytes-long-000000",
    "messaging.jwt.issuer=test-issuer","messaging.jwt.audience=test-audience",
    "messaging.admin.token=test-admin-token","spring.jpa.properties.hibernate.default_schema=messaging_core",
    "messaging.dashboard-auth.mfa-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
    "messaging.dashboard-auth.mail-from=test@example.org"
})
class DashboardHumanAuthIT {
    @TestConfiguration static class Database {
        @Bean @ServiceConnection PostgreSQLContainer<?> postgresContainer() { return new PostgreSQLContainer<>("postgres:17-alpine"); }
    }
    @MockBean DashboardMailer mailer;
    @Autowired TestRestTemplate http;
    @Autowired TenantRepository tenants;
    @Autowired DashboardTotp totp;

    @Test void invitationActivationTotpRefreshAndReset() {
        AtomicReference<String> inviteToken=new AtomicReference<>();
        AtomicReference<String> resetToken=new AtomicReference<>();
        when(mailer.configured()).thenReturn(true);
        doAnswer(invocation -> {
            String path=invocation.getArgument(1);
            if ("/activate".equals(path)) inviteToken.set(invocation.getArgument(2));
            else resetToken.set(invocation.getArgument(2));
            return null;
        }).when(mailer).sendLink(anyString(),anyString(),anyString(),anyString());
        Tenant tenant=tenants.save(new Tenant(TenantId.newId(),"Human auth", "client_"+UUID.randomUUID(),"hash",Instant.now()));
        HttpHeaders admin=json(); admin.set("X-Admin-Token","test-admin-token");
        String invite="{\"tenantId\":\""+tenant.id().value()+"\",\"email\":\"admin@example.org\"}";
        assertEquals(HttpStatus.ACCEPTED,http.exchange("/api/v1/admin/dashboard-invitations",HttpMethod.POST,new HttpEntity<>(invite,admin),String.class).getStatusCode());
        assertEquals(HttpStatus.CONFLICT,http.exchange("/api/v1/admin/dashboard-invitations",HttpMethod.POST,new HttpEntity<>(invite,admin),String.class).getStatusCode());
        assertNotNull(inviteToken.get());
        String activation="{\"token\":\""+inviteToken.get()+"\",\"password\":\"very-long-password-123\"}";
        assertEquals(HttpStatus.NO_CONTENT,http.exchange("/api/v1/dashboard-auth/activate",HttpMethod.POST,new HttpEntity<>(activation,json()),String.class).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST,http.exchange("/api/v1/dashboard-auth/activate",HttpMethod.POST,new HttpEntity<>(activation,json()),String.class).getStatusCode());
        String login="{\"email\":\"admin@example.org\",\"password\":\"very-long-password-123\"}";
        var challenge=http.exchange("/api/v1/dashboard-auth/login",HttpMethod.POST,new HttpEntity<>(login,json()),JsonNode.class);
        assertEquals("TOTP_SETUP_REQUIRED",challenge.getBody().path("nextStep").asText());
        String challengeValue=challenge.getBody().path("challenge").asText();
        var setup=http.exchange("/api/v1/dashboard-auth/mfa/setup",HttpMethod.POST,new HttpEntity<>("{\"challenge\":\""+challengeValue+"\"}",json()),JsonNode.class);
        String secret=setup.getBody().path("secret").asText();
        assertTrue(setup.getBody().path("otpauthUri").asText().startsWith("otpauth://totp/"));
        String code=totp.code(secret,Instant.now().getEpochSecond()/30);
        var confirmed=http.exchange("/api/v1/dashboard-auth/mfa/confirm",HttpMethod.POST,
            new HttpEntity<>("{\"challenge\":\""+challengeValue+"\",\"code\":\""+code+"\"}",json()),JsonNode.class);
        assertEquals(HttpStatus.OK,confirmed.getStatusCode());
        assertEquals(8,confirmed.getBody().path("recoveryCodes").size());
        String cookie=confirmed.getHeaders().getFirst(HttpHeaders.SET_COOKIE).split(";",2)[0];
        HttpHeaders refresh=json(); refresh.set("X-Dashboard-Request","1"); refresh.set(HttpHeaders.COOKIE,cookie);
        var rotated=http.exchange("/api/v1/dashboard-auth/refresh",HttpMethod.POST,new HttpEntity<>("{}",refresh),JsonNode.class);
        assertEquals(HttpStatus.OK,rotated.getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST,http.exchange("/api/v1/dashboard-auth/refresh",HttpMethod.POST,new HttpEntity<>("{}",refresh),String.class).getStatusCode());
        var next=http.exchange("/api/v1/dashboard-auth/login",HttpMethod.POST,new HttpEntity<>(login,json()),JsonNode.class);
        assertEquals("TOTP_REQUIRED",next.getBody().path("nextStep").asText());
        String recovery=confirmed.getBody().path("recoveryCodes").get(0).asText();
        var verified=http.exchange("/api/v1/dashboard-auth/mfa/verify",HttpMethod.POST,
            new HttpEntity<>("{\"challenge\":\""+next.getBody().path("challenge").asText()+"\",\"code\":\""+recovery+"\"}",json()),JsonNode.class);
        assertEquals(HttpStatus.OK,verified.getStatusCode());
        HttpHeaders bearer=new HttpHeaders(); bearer.setBearerAuth(verified.getBody().path("accessToken").asText());
        assertEquals(HttpStatus.OK,http.exchange("/api/v1/dashboard-auth/me",HttpMethod.GET,new HttpEntity<>(bearer),String.class).getStatusCode());
        assertEquals(HttpStatus.ACCEPTED,http.exchange("/api/v1/dashboard-auth/password-reset/request",HttpMethod.POST,
            new HttpEntity<>("{\"email\":\"admin@example.org\"}",json()),String.class).getStatusCode());
        assertNotNull(resetToken.get());
        String reset="{\"token\":\""+resetToken.get()+"\",\"password\":\"another-long-password-456\"}";
        assertEquals(HttpStatus.NO_CONTENT,http.exchange("/api/v1/dashboard-auth/password-reset/confirm",HttpMethod.POST,new HttpEntity<>(reset,json()),String.class).getStatusCode());
        HttpHeaders oldRefresh=json(); oldRefresh.set("X-Dashboard-Request","1");
        oldRefresh.set(HttpHeaders.COOKIE,verified.getHeaders().getFirst(HttpHeaders.SET_COOKIE).split(";",2)[0]);
        assertEquals(HttpStatus.BAD_REQUEST,http.exchange("/api/v1/dashboard-auth/refresh",HttpMethod.POST,new HttpEntity<>("{}",oldRefresh),String.class).getStatusCode());
    }
    private static HttpHeaders json() { HttpHeaders headers=new HttpHeaders(); headers.setContentType(MediaType.APPLICATION_JSON); return headers; }
}
