package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.messager.core.domain.TenantId;
import io.messager.core.infrastructure.security.DashboardMailer;
import io.messager.core.infrastructure.security.DashboardTotp;
import io.messager.core.support.ApiIT;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = {"messaging.dashboard-auth.mail-from=test@example.org"})
class UserManagementIT extends ApiIT {
    @MockBean DashboardMailer mailer;
    @Autowired DashboardTotp totp;
    private final Map<String, String> activationTokens = new ConcurrentHashMap<>();
    private final Map<String, String> resetTokens = new ConcurrentHashMap<>();

    @BeforeEach
    void mailSetup() {
        when(mailer.configured()).thenReturn(true);
        doAnswer(invocation -> {
            String email = invocation.getArgument(0), path = invocation.getArgument(1), token = invocation.getArgument(2);
            ("/activate".equals(path) ? activationTokens : resetTokens).put(email, token);
            return null;
        }).when(mailer).sendLink(anyString(), anyString(), anyString(), anyString());
    }

    // ---------- helpers for the real login flow ----------
    private record LoggedIn(String access, String refreshCookie, String totpSecret) { }

    private LoggedIn activateAndLogin(String email, String password, String totpSecretOrNull) {
        if (activationTokens.containsKey(email)) {
            assertEquals(204, call("POST", "/api/v1/dashboard-auth/activate", null, "{\"token\":\"" + activationTokens.remove(email) + "\",\"password\":\"" + password + "\"}").status());
        }
        return login(email, password, totpSecretOrNull);
    }

    private LoggedIn login(String email, String password, String totpSecretOrNull) {
        var challenge = post("/api/v1/dashboard-auth/login", null, "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}");
        assertEquals(200, challenge.status(), challenge.raw());
        String value = challenge.json().path("challenge").asText();
        String secret = totpSecretOrNull;
        Resp done;
        if (secret == null) {
            secret = post("/api/v1/dashboard-auth/mfa/setup", null, "{\"challenge\":\"" + value + "\"}").json().path("secret").asText();
            done = post("/api/v1/dashboard-auth/mfa/confirm", null, "{\"challenge\":\"" + value + "\",\"code\":\"" + totp.code(secret, Instant.now().getEpochSecond() / 30) + "\"}");
        } else {
            done = post("/api/v1/dashboard-auth/mfa/verify", null, "{\"challenge\":\"" + value + "\",\"code\":\"" + nextCode(secret) + "\"}");
        }
        assertEquals(200, done.status(), done.raw());
        return new LoggedIn(done.json().path("accessToken").asText(), done.header("Set-Cookie").split(";", 2)[0], secret);
    }

    private String nextCode(String secret) {
        // Codes are single-use per 30s counter; the test simulates time passing by clearing the replay marker.
        jdbc.update("UPDATE messaging_core.dashboard_users SET totp_last_counter=NULL");
        return totp.code(secret, Instant.now().getEpochSecond() / 30);
    }

    // ---------- tests ----------
    @Test
    void fullSessionLifecycleWithAuditNotificationLockoutAndRevocation() {
        TenantId tenant = newTenant();
        String email = "owner-" + UUID.randomUUID().toString().substring(0, 6) + "@example.org", password = "very-long-password-123";
        assertEquals(202, call("POST", "/api/v1/admin/dashboard-invitations", null, "{\"tenantId\":\"" + tenant.value() + "\",\"email\":\"" + email + "\"}", "X-Admin-Token", "test-admin-token").status());
        LoggedIn first = activateAndLogin(email, password, null);

        // the bootstrap user of a tenant is its OWNER, and the access token is bound to a server-side session
        var me = get("/api/v1/dashboard-auth/me", first.access());
        assertEquals("OWNER", me.json().path("role").asText());
        String sid = claims(first.access()).path("sid").asText();
        assertFalse(sid.isBlank());
        var sessions = get("/api/v1/dashboard-users/sessions", first.access());
        assertEquals(200, sessions.status());
        assertEquals(1, sessions.json().size());
        assertTrue(sessions.json().get(0).path("current").asBoolean());

        // login is audited (success), with request id + ip
        var audit = get("/api/v1/audit-events?action=LOGIN_SUCCEEDED", first.access()).json();
        assertEquals(1, audit.size());
        assertFalse(audit.get(0).path("requestId").asText().isBlank());

        // an unfamiliar address triggers a best-effort notification (the original session is re-labelled as another IP)
        jdbc.update("UPDATE messaging_core.dashboard_sessions SET ip_address='203.0.113.9' WHERE user_id=(SELECT id FROM messaging_core.dashboard_users WHERE email=?)", email);
        LoggedIn second = login(email, password, first.totpSecret());
        verify(mailer, atLeastOnce()).sendNotice(eq(email), contains("Novo acesso"), anyString());
        assertEquals(2, get("/api/v1/dashboard-users/sessions", second.access()).json().size());

        // logout revokes the session immediately: the old access token stops working
        HttpRefresh refresh = new HttpRefresh(first.refreshCookie());
        assertEquals(204, refresh.logout(this).status());
        assertEquals(401, get("/api/v1/dashboard-auth/me", first.access()).status());
        assertEquals(200, get("/api/v1/dashboard-auth/me", second.access()).status());

        // global logout ends every session of the user
        assertEquals(204, post("/api/v1/dashboard-auth/logout-all", second.access(), null).status());
        assertEquals(401, get("/api/v1/dashboard-auth/me", second.access()).status());
        LoggedIn third = login(email, password, first.totpSecret());
        assertEquals(200, get("/api/v1/dashboard-auth/me", third.access()).status());

        // password reset revokes sessions too
        assertEquals(202, post("/api/v1/dashboard-auth/password-reset/request", null, "{\"email\":\"" + email + "\"}").status());
        assertEquals(204, post("/api/v1/dashboard-auth/password-reset/confirm", null, "{\"token\":\"" + resetTokens.get(email) + "\",\"password\":\"another-long-password-456\"}").status());
        assertEquals(401, get("/api/v1/dashboard-auth/me", third.access()).status());

        // lockout after repeated failures (5), audited; correct password is refused while locked
        for (int i = 0; i < 5; i++) assertEquals(401, post("/api/v1/dashboard-auth/login", null, "{\"email\":\"" + email + "\",\"password\":\"wrong-password-" + i + "!!\"}").status());
        assertEquals(401, post("/api/v1/dashboard-auth/login", null, "{\"email\":\"" + email + "\",\"password\":\"another-long-password-456\"}").status());
        var actions = jdbc.queryForList("SELECT action FROM messaging_core.audit_events WHERE tenant_id=?", String.class, tenant.value());
        assertTrue(actions.contains("LOGIN_FAILED"));
        assertTrue(actions.contains("LOGIN_LOCKED"));
        assertTrue(actions.contains("PASSWORD_RESET"));
        assertTrue(actions.contains("LOGOUT_ALL"));
        assertTrue(actions.contains("USER_ACTIVATED"));
    }

    /** Minimal helper: logout requires the refresh cookie and the dashboard marker header. */
    private record HttpRefresh(String cookie) {
        Resp logout(UserManagementIT it) { return it.call("POST", "/api/v1/dashboard-auth/logout", null, "{}", "X-Dashboard-Request", "1", "Cookie", cookie); }
    }

    @Test
    void roleMatrixOnOperationalEndpoints() {
        TenantId t = newTenant();
        DashUser owner = dashUser(t, "OWNER"), admin = dashUser(t, "ADMIN"), operator = dashUser(t, "OPERATOR"), viewer = dashUser(t, "VIEWER"), billing = dashUser(t, "BILLING");
        String randomContact = "/api/v1/contacts/" + UUID.randomUUID() + "/allow";
        // reads
        for (DashUser u : new DashUser[] {owner, admin, operator, viewer}) assertEquals(200, get("/api/v1/channels", u.token()).status(), u.email());
        assertEquals(403, get("/api/v1/channels", billing.token()).status());
        assertEquals(200, get("/api/v1/audit-events", viewer.token()).status());
        assertEquals(403, get("/api/v1/audit-events", operator.token()).status());
        // channel management: only OWNER/ADMIN
        assertEquals(200, post("/api/v1/channels", owner.token(), "{\"channelType\":\"WHATSAPP\"}").status());
        assertEquals(200, post("/api/v1/channels", admin.token(), "{\"channelType\":\"WHATSAPP\"}").status());
        assertEquals(403, post("/api/v1/channels", operator.token(), "{\"channelType\":\"WHATSAPP\"}").status());
        assertEquals(403, post("/api/v1/channels", viewer.token(), "{\"channelType\":\"WHATSAPP\"}").status());
        // contacts: OPERATOR may manage (404 = reached the handler), VIEWER may not
        assertEquals(404, post(randomContact, operator.token(), null).status());
        assertEquals(403, post(randomContact, viewer.token(), null).status());
        // callbacks/integrations/printers management: OWNER/ADMIN only
        assertEquals(403, post("/api/v1/callbacks", operator.token(), "{\"url\":\"https://example.com/h\"}").status());
        assertEquals(403, post("/api/v1/integrations", operator.token(), "{\"slug\":\"x1\",\"name\":\"x\",\"integrationType\":\"CUSTOM\"}").status());
        assertEquals(200, get("/api/v1/integrations", operator.token()).status());
        assertEquals(403, get("/api/v1/integrations", billing.token()).status());
        // user administration: OWNER/ADMIN only
        assertEquals(200, get("/api/v1/dashboard-users", owner.token()).status());
        assertEquals(200, get("/api/v1/dashboard-users", admin.token()).status());
        for (DashUser u : new DashUser[] {operator, viewer, billing}) assertEquals(403, get("/api/v1/dashboard-users", u.token()).status());
    }

    @Test
    void adminAndOwnerHierarchyAndSelfProtection() {
        TenantId t = newTenant();
        DashUser owner = dashUser(t, "OWNER"), admin = dashUser(t, "ADMIN"), operator = dashUser(t, "OPERATOR");

        // invitations follow the hierarchy
        assertEquals(403, post("/api/v1/dashboard-users/invite", admin.token(), "{\"email\":\"a1@example.org\",\"role\":\"ADMIN\"}").status());
        assertEquals(403, post("/api/v1/dashboard-users/invite", admin.token(), "{\"email\":\"a2@example.org\",\"role\":\"OWNER\"}").status());
        assertEquals(202, post("/api/v1/dashboard-users/invite", admin.token(), "{\"email\":\"op-" + t.value() + "@example.org\",\"role\":\"OPERATOR\"}").status());
        assertEquals(202, post("/api/v1/dashboard-users/invite", owner.token(), "{\"email\":\"ad-" + t.value() + "@example.org\",\"role\":\"ADMIN\"}").status());
        assertEquals(409, post("/api/v1/dashboard-users/invite", owner.token(), "{\"email\":\"ad-" + t.value() + "@example.org\",\"role\":\"ADMIN\"}").status());
        assertEquals(400, post("/api/v1/dashboard-users/invite", owner.token(), "{\"email\":\"zz@example.org\",\"role\":\"GOD\"}").status());
        assertTrue(actionsOf(t).contains("USER_INVITED"));

        // an ADMIN cannot touch an OWNER or another ADMIN; nobody can act on themselves
        assertEquals(403, call("PATCH", "/api/v1/dashboard-users/" + owner.id() + "/role", admin.token(), "{\"role\":\"VIEWER\"}").status());
        assertEquals(403, post("/api/v1/dashboard-users/" + owner.id() + "/disable", admin.token(), null).status());
        assertEquals(403, call("DELETE", "/api/v1/dashboard-users/" + owner.id(), admin.token(), null).status());
        assertEquals(409, post("/api/v1/dashboard-users/" + admin.id() + "/disable", admin.token(), null).status());
        assertEquals("cannot_modify_self", call("PATCH", "/api/v1/dashboard-users/" + owner.id() + "/role", owner.token(), "{\"role\":\"ADMIN\"}").json().path("code").asText());

        // role change applies immediately: the promoted user's old token is invalid, a re-issued one works
        var promoted = call("PATCH", "/api/v1/dashboard-users/" + operator.id() + "/role", admin.token(), "{\"role\":\"VIEWER\"}");
        assertEquals(200, promoted.status());
        assertEquals("VIEWER", promoted.json().path("role").asText());
        assertEquals(401, get("/api/v1/channels", operator.token()).status());
        assertEquals(403, call("PATCH", "/api/v1/dashboard-users/" + operator.id() + "/role", admin.token(), "{\"role\":\"ADMIN\"}").status(), "ADMIN cannot grant ADMIN");
        assertEquals(200, call("PATCH", "/api/v1/dashboard-users/" + operator.id() + "/role", owner.token(), "{\"role\":\"ADMIN\"}").status());
        assertTrue(actionsOf(t).containsAll(java.util.Set.of("USER_ROLE_CHANGED")));
    }

    @Test
    void disableEnableDeleteAndSessionRevocationAreEnforcedAndScopedToTheTenant() {
        TenantId t = newTenant(), other = newTenant();
        DashUser owner = dashUser(t, "OWNER"), viewer = dashUser(t, "VIEWER"), victim = dashUser(t, "OPERATOR");
        DashUser foreignOwner = dashUser(other, "OWNER");
        assertEquals(200, get("/api/v1/channels", victim.token()).status());

        var disabled = post("/api/v1/dashboard-users/" + victim.id() + "/disable", owner.token(), null);
        assertEquals("DISABLED", disabled.json().path("status").asText());
        assertEquals(401, get("/api/v1/channels", victim.token()).status(), "disabled user's session dies immediately");
        assertEquals(409, post("/api/v1/dashboard-users/" + victim.id() + "/disable", owner.token(), null).status());
        assertEquals("ACTIVE", post("/api/v1/dashboard-users/" + victim.id() + "/enable", owner.token(), null).json().path("status").asText());
        assertEquals(409, post("/api/v1/dashboard-users/" + victim.id() + "/enable", owner.token(), null).status());

        // other tenants cannot see, change, or revoke anything here
        assertEquals(404, post("/api/v1/dashboard-users/" + victim.id() + "/disable", foreignOwner.token(), null).status());
        assertEquals(404, call("PATCH", "/api/v1/dashboard-users/" + victim.id() + "/role", foreignOwner.token(), "{\"role\":\"VIEWER\"}").status());
        assertEquals(404, call("DELETE", "/api/v1/dashboard-users/" + victim.id(), foreignOwner.token(), null).status());
        assertEquals(1, get("/api/v1/dashboard-users", foreignOwner.token()).json().size());
        assertEquals(404, post("/api/v1/dashboard-users/sessions/revoke-all", foreignOwner.token(), "{\"userId\":\"" + victim.id() + "\"}").status());
        var foreignSessions = get("/api/v1/dashboard-users/sessions", foreignOwner.token()).json();
        assertEquals(1, foreignSessions.size());
        assertEquals(404, call("DELETE", "/api/v1/dashboard-users/sessions/" + viewer.sessionId(), foreignOwner.token(), null).status());

        // tenant-wide revoke spares the caller's own session by default and never touches other tenants
        var revoked = post("/api/v1/dashboard-users/sessions/revoke-all", owner.token(), null);
        assertEquals(200, revoked.status());
        assertEquals(1, revoked.json().path("revoked").asInt(), "the disabled user's session was already revoked");
        assertEquals(401, get("/api/v1/channels", viewer.token()).status());
        assertEquals(401, get("/api/v1/channels", victim.token()).status());
        assertEquals(200, get("/api/v1/channels", owner.token()).status());
        assertEquals(200, get("/api/v1/channels", foreignOwner.token()).status());
        var everyone = post("/api/v1/dashboard-users/sessions/revoke-all", owner.token(), "{\"keepCurrent\":false}");
        assertEquals(1, everyone.json().path("revoked").asInt());
        assertEquals(401, get("/api/v1/dashboard-users", owner.token()).status());

        DashUser owner2 = dashUser(t, "OWNER");
        var listed = get("/api/v1/dashboard-users?includeInactive=true", owner2.token());
        assertEquals(200, listed.status());
        assertEquals(204, call("DELETE", "/api/v1/dashboard-users/" + victim.id(), owner2.token(), null).status());
        assertEquals(404, call("DELETE", "/api/v1/dashboard-users/" + victim.id(), owner2.token(), null).status());
        assertTrue(actionsOf(t).containsAll(java.util.Set.of("USER_DISABLED", "USER_ENABLED", "USER_DELETED", "SESSIONS_REVOKED")));
    }

    @Test
    void refreshTokensIssuedBeforeSessionsExistedKeepWorking() throws Exception {
        // Simulates a browser holding a refresh cookie minted by the previous release (no session_id): it must upgrade in place, not log the user out.
        TenantId t = newTenant();
        DashUser user = dashUser(t, "ADMIN");
        jdbc.update("UPDATE messaging_core.dashboard_users SET totp_enabled=true WHERE id=?", user.id());
        jdbc.update("DELETE FROM messaging_core.dashboard_sessions WHERE user_id=?", user.id());
        String raw = "legacy-refresh-" + UUID.randomUUID();
        byte[] hash = java.security.MessageDigest.getInstance("SHA-256").digest(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        jdbc.update("INSERT INTO messaging_core.dashboard_auth_tokens(token_hash,user_id,purpose,expires_at,session_id) VALUES (?,?,?,now()+interval '1 day',NULL)", hash, user.id(), "REFRESH");

        var refreshed = call("POST", "/api/v1/dashboard-auth/refresh", null, "{}", "X-Dashboard-Request", "1", "Cookie", "messager_refresh=" + raw);
        assertEquals(200, refreshed.status(), refreshed.raw());
        String access = refreshed.json().path("accessToken").asText();
        assertFalse(claims(access).path("sid").asText().isBlank(), "the refreshed token is now session-bound");
        assertEquals(200, get("/api/v1/dashboard-auth/me", access).status());
        assertEquals(1, get("/api/v1/dashboard-users/sessions", access).json().size());
        assertEquals(400, call("POST", "/api/v1/dashboard-auth/refresh", null, "{}", "X-Dashboard-Request", "1", "Cookie", "messager_refresh=" + raw).status(), "the legacy token is single-use");
    }

    @Test
    void listIsPaginatedFilteredAndSorted() {
        TenantId t = newTenant();
        DashUser owner = dashUser(t, "OWNER");
        for (int i = 0; i < 3; i++) dashUser(t, "VIEWER");
        var page = get("/api/v1/dashboard-users?size=2&sort=email,asc", owner.token());
        assertEquals(2, page.json().size());
        assertEquals("4", page.header("X-Total-Count"));
        assertEquals(3, get("/api/v1/dashboard-users?role=VIEWER", owner.token()).json().size());
        assertEquals(1, get("/api/v1/dashboard-users?q=owner-", owner.token()).json().size());
        assertEquals(400, get("/api/v1/dashboard-users?role=NOPE", owner.token()).status());
        assertEquals(400, get("/api/v1/dashboard-users?sort=password_hash", owner.token()).status());
        JsonNode first = get("/api/v1/dashboard-users", owner.token()).json().get(0);
        assertFalse(first.has("passwordHash"));
        assertFalse(first.has("totpSecret"));
    }

    private java.util.Set<String> actionsOf(TenantId t) {
        return new java.util.HashSet<>(jdbc.queryForList("SELECT DISTINCT action FROM messaging_core.audit_events WHERE tenant_id=?", String.class, t.value()));
    }
}
