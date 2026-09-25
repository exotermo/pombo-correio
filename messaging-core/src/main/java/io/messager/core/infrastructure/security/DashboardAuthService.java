package io.messager.core.infrastructure.security;

import io.messager.core.application.AuditEventRepository;
import io.messager.core.domain.AuditEvent;
import io.messager.core.domain.TenantId;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DashboardAuthService {
    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwords;
    private final DashboardMfaCipher cipher;
    private final DashboardTotp totp;
    private final DashboardAccessTokenIssuer tokens;
    private final DashboardMailer mailer;
    private final DashboardSessions sessions;
    private final AuditEventRepository audit;
    private final SecureRandom random = new SecureRandom();
    private final String dummyHash;

    public DashboardAuthService(JdbcTemplate jdbc, PasswordEncoder passwords, DashboardMfaCipher cipher,
                                DashboardTotp totp, DashboardAccessTokenIssuer tokens, DashboardMailer mailer,
                                DashboardSessions sessions, AuditEventRepository audit) {
        this.jdbc=jdbc; this.passwords=passwords; this.cipher=cipher; this.totp=totp;
        this.tokens=tokens; this.mailer=mailer; this.sessions=sessions; this.audit=audit; this.dummyHash=passwords.encode("not-a-real-dashboard-password");
    }

    @Transactional
    public void invite(UUID tenantId, String email, String role) { invite(tenantId, email, role, "system"); }

    /** Actor-aware invite. Only the five known roles are accepted; the actor's right to grant the role is checked by the caller. */
    @Transactional
    public void invite(UUID tenantId, String email, String role, String actor) {
        if (!mailer.configured()) throw new UnavailableException();
        if (DashboardRole.parse(role).isEmpty()) throw new IllegalArgumentException("invalid role");
        String normalized=normalize(email);
        Boolean tenantExists=jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM messaging_core.tenants WHERE id=?)",Boolean.class,tenantId);
        if (!Boolean.TRUE.equals(tenantExists)) throw new InvalidTokenException();
        UUID id=UUID.randomUUID();
        try {
            jdbc.update("INSERT INTO messaging_core.dashboard_users(id,tenant_id,email,role,status) VALUES (?,?,?,?,'INVITED')",
                id,tenantId,normalized,role);
        } catch (DuplicateKeyException exception) {
            throw new UserAlreadyExistsException();
        }
        String raw=newToken(id,"INVITE",Duration.ofHours(24));
        mailer.sendLink(normalized,"/activate",raw,"Ative seu acesso ao Messager");
        audit(tenantId,"USER_INVITED",id,actor,"User invited with role "+role,AuditEvent.SUCCESS,null);
    }

    public boolean hasUsers(UUID tenantId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM messaging_core.dashboard_users WHERE tenant_id=?)",Boolean.class,tenantId));
    }

    @Transactional
    public void activate(String token, String password) {
        validatePassword(password);
        User user=consume(token,"INVITE");
        jdbc.update("UPDATE messaging_core.dashboard_users SET password_hash=?,status='ACTIVE',updated_at=now() WHERE id=? AND status='INVITED'",
            passwords.encode(password),user.id());
        audit(user.tenantId(),"USER_ACTIVATED",user.id(),user.id().toString(),"Invitation accepted",AuditEvent.SUCCESS,null);
    }

    @Transactional(noRollbackFor=AuthException.class)
    public LoginChallenge login(String email, String password, String ip) {
        String normalized=normalize(email);
        rateLimit("login:"+normalized+":"+ip,10);
        User user=findByEmail(normalized);
        boolean valid=user!=null && user.passwordHash()!=null && passwords.matches(password,user.passwordHash());
        if (user==null) passwords.matches(password,dummyHash);
        if (!valid || !"ACTIVE".equals(user.status()) || (user.lockedUntil()!=null && user.lockedUntil().isAfter(Instant.now()))) {
            if (user!=null && "ACTIVE".equals(user.status())) {
                Integer failed=jdbc.queryForObject("""
                    UPDATE messaging_core.dashboard_users SET failed_logins=failed_logins+1,
                    locked_until=CASE WHEN failed_logins+1>=5 THEN now()+interval '15 minutes' ELSE locked_until END
                    WHERE id=? RETURNING failed_logins
                    """,Integer.class,user.id());
                boolean lockedNow=failed!=null && failed>=5;
                audit(user.tenantId(),lockedNow ? "LOGIN_LOCKED" : "LOGIN_FAILED",user.id(),user.id().toString(),
                    lockedNow ? "Account locked for 15 minutes after repeated failures" : "Password login rejected",AuditEvent.FAILURE,
                    user.lockedUntil()!=null && user.lockedUntil().isAfter(Instant.now()) ? "account locked" : "invalid credentials");
            }
            throw new AuthException();
        }
        jdbc.update("UPDATE messaging_core.dashboard_users SET failed_logins=0,locked_until=NULL WHERE id=?",user.id());
        String challenge=newToken(user.id(),"CHALLENGE",Duration.ofMinutes(5));
        return new LoginChallenge(challenge,user.totpEnabled() ? "TOTP_REQUIRED" : "TOTP_SETUP_REQUIRED");
    }

    @Transactional
    public TotpSetup setupTotp(String challenge) {
        User user=challengeUser(challenge);
        if (user.totpEnabled()) throw new AuthException();
        if (!cipher.configured()) throw new UnavailableException();
        String secret=totp.newSecret();
        jdbc.update("UPDATE messaging_core.dashboard_users SET totp_secret_encrypted=?,totp_last_counter=NULL WHERE id=?",
            cipher.encrypt(secret,user.id().toString().getBytes(StandardCharsets.UTF_8)),user.id());
        String label=java.net.URLEncoder.encode("Messager:"+user.email(),StandardCharsets.UTF_8);
        String uri="otpauth://totp/"+label+"?secret="+secret+"&issuer=Messager&algorithm=SHA1&digits=6&period=30";
        return new TotpSetup(secret,uri);
    }

    @Transactional(noRollbackFor=AuthException.class)
    public CompletedLogin confirmTotp(String challenge,String code,String ip,String userAgent) {
        User user=challengeUser(challenge);
        if (user.totpEnabled() || user.totpSecret()==null) throw new AuthException();
        long counter=checkTotp(user,code);
        if (counter<0) { failedChallenge(challenge); throw new AuthException(); }
        jdbc.update("UPDATE messaging_core.dashboard_users SET totp_enabled=true,totp_last_counter=?,updated_at=now() WHERE id=?",
            counter,user.id());
        List<String> recoveryCodes=new ArrayList<>();
        for(int i=0;i<8;i++) {
            byte[] bytes=new byte[12]; random.nextBytes(bytes);
            String recovery=java.util.HexFormat.of().withUpperCase().formatHex(bytes);
            recoveryCodes.add(recovery);
            jdbc.update("INSERT INTO messaging_core.dashboard_recovery_codes(user_id,code_hash) VALUES (?,?)",user.id(),sha256(recovery));
        }
        consume(challenge,"CHALLENGE");
        return new CompletedLogin(loginSession(user,ip,userAgent),recoveryCodes);
    }

    @Transactional(noRollbackFor=AuthException.class)
    public Session verifyTotp(String challenge,String code,String ip,String userAgent) {
        User user=challengeUser(challenge);
        if (!user.totpEnabled()) throw new AuthException();
        long counter=checkTotp(user,code);
        boolean recovery=false;
        if(counter<0 && code!=null && code.matches("[A-Fa-f0-9]{24}")) {
            recovery=jdbc.update("UPDATE messaging_core.dashboard_recovery_codes SET consumed_at=now() WHERE user_id=? AND code_hash=? AND consumed_at IS NULL",
                user.id(),sha256(code.toUpperCase(Locale.ROOT)))>0;
        }
        if(counter<0 && !recovery) {
            failedChallenge(challenge);
            audit(user.tenantId(),"LOGIN_FAILED",user.id(),user.id().toString(),"Second factor rejected",AuditEvent.FAILURE,"invalid verification code");
            throw new AuthException();
        }
        if(counter>=0) jdbc.update("UPDATE messaging_core.dashboard_users SET totp_last_counter=? WHERE id=? AND (totp_last_counter IS NULL OR totp_last_counter<?)",counter,user.id(),counter);
        consume(challenge,"CHALLENGE");
        return loginSession(user,ip,userAgent);
    }

    @Transactional
    public void requestReset(String email,String ip) {
        if (!mailer.configured()) throw new UnavailableException();
        String normalized=normalize(email);
        rateLimit("reset:"+normalized+":"+ip,5);
        User user=findByEmail(normalized);
        if(user==null || !"ACTIVE".equals(user.status())) return;
        String raw=newToken(user.id(),"RESET",Duration.ofMinutes(30));
        try { mailer.sendLink(normalized,"/reset-password",raw,"Recupere sua senha do Messager"); }
        catch(RuntimeException exception) { jdbc.update("DELETE FROM messaging_core.dashboard_auth_tokens WHERE token_hash=?",sha256(raw)); }
    }

    @Transactional
    public void resetPassword(String token,String password) {
        validatePassword(password);
        User user=consume(token,"RESET");
        jdbc.update("UPDATE messaging_core.dashboard_users SET password_hash=?,failed_logins=0,locked_until=NULL,updated_at=now() WHERE id=?",
            passwords.encode(password),user.id());
        jdbc.update("UPDATE messaging_core.dashboard_auth_tokens SET consumed_at=now() WHERE user_id=? AND purpose IN ('CHALLENGE','REFRESH') AND consumed_at IS NULL",user.id());
        int revoked=sessions.revokeForUser(user.id(),"PASSWORD_RESET");
        audit(user.tenantId(),"PASSWORD_RESET",user.id(),user.id().toString(),"Password reset; "+revoked+" session(s) revoked",AuditEvent.SUCCESS,null);
    }

    @Transactional
    public Session refresh(String refreshToken,String ip,String userAgent) {
        if(refreshToken==null || refreshToken.length()>200) throw new InvalidTokenException();
        List<UUID[]> rows=jdbc.query("""
            UPDATE messaging_core.dashboard_auth_tokens SET consumed_at=now()
            WHERE token_hash=? AND purpose='REFRESH' AND consumed_at IS NULL AND expires_at>now()
            RETURNING user_id,session_id
            """,(rs,row)->new UUID[]{rs.getObject(1,UUID.class),rs.getObject(2,UUID.class)},sha256(refreshToken));
        if(rows.isEmpty()) throw new InvalidTokenException();
        User user=findById(rows.getFirst()[0]);
        if(user==null || !"ACTIVE".equals(user.status()) || !user.totpEnabled()) throw new AuthException();
        UUID sessionId=rows.getFirst()[1];
        if(sessionId==null) sessionId=sessions.create(user.id(),user.tenantId(),ip,userAgent); // refresh token issued before sessions existed
        else if(!sessions.isActive(sessionId)) throw new AuthException();
        else sessions.touch(sessionId);
        return session(user,sessionId);
    }

    @Transactional
    public void logout(String refreshToken) {
        if(refreshToken==null || refreshToken.isBlank() || refreshToken.length()>200) return;
        byte[] hash=sha256(refreshToken);
        sessions.sessionOfRefreshToken(hash).ifPresent(id->sessions.revoke(id,"LOGOUT"));
        jdbc.update("UPDATE messaging_core.dashboard_auth_tokens SET consumed_at=now() WHERE token_hash=? AND purpose='REFRESH' AND consumed_at IS NULL",hash);
    }

    /** Global logout: every session of the calling user ends, including the current one. */
    @Transactional
    public int logoutAll(UUID userId,UUID tenantId) {
        int count=sessions.revokeForUser(userId,"LOGOUT_ALL");
        jdbc.update("UPDATE messaging_core.dashboard_auth_tokens SET consumed_at=now() WHERE user_id=? AND purpose='REFRESH' AND consumed_at IS NULL",userId);
        audit(tenantId,"LOGOUT_ALL",userId,userId.toString(),count+" session(s) revoked by the user",AuditEvent.SUCCESS,null);
        return count;
    }

    public UserInfo userInfo(UUID userId) {
        User user=findById(userId);
        if(user==null || !"ACTIVE".equals(user.status())) throw new AuthException();
        return new UserInfo(user.id(),user.tenantId(),user.email(),user.role(),user.totpEnabled());
    }

    private User challengeUser(String raw) {
        if(raw==null || raw.length()>200) throw new AuthException();
        List<User> users=jdbc.query("""
            SELECT u.* FROM messaging_core.dashboard_auth_tokens t JOIN messaging_core.dashboard_users u ON u.id=t.user_id
            WHERE t.token_hash=? AND t.purpose='CHALLENGE' AND t.consumed_at IS NULL AND t.expires_at>now()
            AND t.attempts<5 AND u.status='ACTIVE' FOR UPDATE OF t,u
            """,DashboardAuthService::map,sha256(raw));
        if(users.isEmpty()) throw new AuthException();
        return users.getFirst();
    }
    private void failedChallenge(String raw) {
        jdbc.update("UPDATE messaging_core.dashboard_auth_tokens SET attempts=attempts+1 WHERE token_hash=? AND purpose='CHALLENGE'",sha256(raw));
    }
    private long checkTotp(User user,String code) {
        if(user.totpSecret()==null) return -1;
        String secret=cipher.decrypt(user.totpSecret(),user.id().toString().getBytes(StandardCharsets.UTF_8));
        return totp.matchingCounter(secret,code,user.lastCounter()==null ? -1 : user.lastCounter(),Instant.now().getEpochSecond());
    }
    /** Creates the session, audits the login and (best effort) notifies the user when it comes from an unfamiliar address. */
    private Session loginSession(User user,String ip,String userAgent) {
        boolean firstEver=!sessions.hasAny(user.id());
        boolean familiar=sessions.seenBefore(user.id(),ip);
        UUID sessionId=sessions.create(user.id(),user.tenantId(),ip,userAgent);
        audit(user.tenantId(),"LOGIN_SUCCEEDED",user.id(),user.id().toString(),"Signed in (session "+sessionId+")",AuditEvent.SUCCESS,null);
        if(!firstEver && !familiar && mailer.configured()) {
            try {
                mailer.sendNotice(user.email(),"Novo acesso à sua conta do Messager",
                    "Detectamos um novo acesso à sua conta.\n\nEndereço IP: "+ip+"\nNavegador: "+(userAgent==null ? "desconhecido" : userAgent)+"\nHorário: "+Instant.now()
                    +"\n\nSe não foi você, redefina sua senha imediatamente e peça a um administrador para revogar as sessões.");
            } catch(RuntimeException exception) { /* notification is best effort and must never block login */ }
        }
        return session(user,sessionId);
    }
    private Session session(User user,UUID sessionId) {
        return new Session(tokens.issue(user.id(),user.tenantId(),user.role(),sessionId),newToken(user.id(),"REFRESH",Duration.ofDays(7),sessionId),900);
    }
    private String newToken(UUID userId,String purpose,Duration ttl) { return newToken(userId,purpose,ttl,null); }
    private String newToken(UUID userId,String purpose,Duration ttl,UUID sessionId) {
        byte[] bytes=new byte[32]; random.nextBytes(bytes);
        String raw=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        jdbc.update("INSERT INTO messaging_core.dashboard_auth_tokens(token_hash,user_id,purpose,expires_at,session_id) VALUES (?,?,?,?,?)",
            sha256(raw),userId,purpose,java.sql.Timestamp.from(Instant.now().plus(ttl)),sessionId);
        return raw;
    }
    private void audit(UUID tenantId,String action,UUID userId,String actor,String details,String result,String error) {
        audit.append(AuditEvent.outcome(new TenantId(tenantId),action,"USER",userId.toString(),actor,details,result,error));
    }
    private User consume(String raw,String purpose) {
        if(raw==null || raw.length()>200) throw new InvalidTokenException();
        List<UUID> ids=jdbc.query("""
            UPDATE messaging_core.dashboard_auth_tokens SET consumed_at=now()
            WHERE token_hash=? AND purpose=? AND consumed_at IS NULL AND expires_at>now()
            RETURNING user_id
            """,(rs,row)->rs.getObject(1,UUID.class),sha256(raw),purpose);
        if(ids.isEmpty()) throw new InvalidTokenException();
        User user=findById(ids.getFirst());
        if(user==null) throw new InvalidTokenException();
        return user;
    }
    private void rateLimit(String key,int max) {
        int attempts=jdbc.queryForObject("""
            INSERT INTO messaging_core.dashboard_auth_rate_limits(key_hash,attempts,window_start) VALUES (?,1,now())
            ON CONFLICT (key_hash) DO UPDATE SET
              attempts=CASE WHEN dashboard_auth_rate_limits.window_start<now()-interval '15 minutes' THEN 1 ELSE dashboard_auth_rate_limits.attempts+1 END,
              window_start=CASE WHEN dashboard_auth_rate_limits.window_start<now()-interval '15 minutes' THEN now() ELSE dashboard_auth_rate_limits.window_start END
            RETURNING attempts
            """,Integer.class,sha256(key));
        if(attempts>max) throw new RateLimitedException();
    }
    private User findByEmail(String email) {
        return jdbc.query("SELECT * FROM messaging_core.dashboard_users WHERE lower(email)=?",DashboardAuthService::map,email).stream().findFirst().orElse(null);
    }
    private User findById(UUID id) {
        return jdbc.query("SELECT * FROM messaging_core.dashboard_users WHERE id=?",DashboardAuthService::map,id).stream().findFirst().orElse(null);
    }
    private static User map(ResultSet rs,int row) throws SQLException {
        var lock=rs.getTimestamp("locked_until");
        long counter=rs.getLong("totp_last_counter");
        boolean counterMissing=rs.wasNull();
        return new User(rs.getObject("id",UUID.class),rs.getObject("tenant_id",UUID.class),rs.getString("email"),
            rs.getString("password_hash"),rs.getString("role"),rs.getString("status"),rs.getBytes("totp_secret_encrypted"),
            rs.getBoolean("totp_enabled"),counterMissing ? null : counter,
            lock==null ? null : lock.toInstant());
    }
    private static String normalize(String email) {
        if(email==null || email.length()>320) throw new IllegalArgumentException("invalid email");
        return email.trim().toLowerCase(Locale.ROOT);
    }
    private static void validatePassword(String password) {
        if(password==null || password.length()<12 || password.length()>64 || password.getBytes(StandardCharsets.UTF_8).length>72)
            throw new IllegalArgumentException("password must be 12-64 characters and at most 72 UTF-8 bytes");
    }
    private static byte[] sha256(String raw) {
        try { return MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)); }
        catch(Exception exception) { throw new IllegalStateException("SHA-256 unavailable"); }
    }
    private record User(UUID id,UUID tenantId,String email,String passwordHash,String role,String status,byte[] totpSecret,
                        boolean totpEnabled,Long lastCounter,Instant lockedUntil) { }
    public record LoginChallenge(String challenge,String nextStep) { }
    public record TotpSetup(String secret,String otpauthUri) { }
    public record Session(String accessToken,String refreshToken,int expiresIn) { }
    public record CompletedLogin(Session session,List<String> recoveryCodes) { }
    public record UserInfo(UUID id,UUID tenantId,String email,String role,boolean mfaEnabled) { }
    public static class AuthException extends RuntimeException { }
    public static class InvalidTokenException extends RuntimeException { }
    public static class RateLimitedException extends RuntimeException { }
    public static class UnavailableException extends RuntimeException { }
    public static class UserAlreadyExistsException extends RuntimeException { }
}
