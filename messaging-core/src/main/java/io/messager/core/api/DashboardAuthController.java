package io.messager.core.api;

import io.messager.core.infrastructure.security.AdminProperties;
import io.messager.core.infrastructure.security.DashboardAuthService;
import io.messager.core.infrastructure.security.DashboardRole;
import io.messager.core.infrastructure.security.DashboardUserService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/dashboard-auth")
public class DashboardAuthController {
    private static final String COOKIE="messager_refresh";
    private final DashboardAuthService auth;
    private final DashboardUserService users;
    private final boolean secureCookie;
    public DashboardAuthController(DashboardAuthService auth,DashboardUserService users,
                                   @Value("${messaging.dashboard-auth.secure-cookie:false}") boolean secureCookie) {
        this.auth=auth; this.users=users; this.secureCookie=secureCookie;
    }

    @PostMapping("/login")
    @Operation(summary="Start human login",description="Body: {email,password}. Returns a five-minute challenge and nextStep TOTP_REQUIRED or TOTP_SETUP_REQUIRED; no access token before MFA.")
    public DashboardAuthService.LoginChallenge login(@Valid @RequestBody LoginRequest request,HttpServletRequest http) {
        return auth.login(request.email(),request.password(),http.getRemoteAddr());
    }

    @PostMapping("/activate")
    @Operation(summary="Activate invited user",description="Consumes a one-use emailed invitation token and sets the password. Body: {token,password}.")
    public ResponseEntity<Void> activate(@Valid @RequestBody TokenPasswordRequest request) {
        auth.activate(request.token(),request.password());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping("/mfa/setup")
    @Operation(summary="Start Google Authenticator setup",description="Uses the post-password challenge. Returns the TOTP secret and otpauthUri once for QR/manual enrollment; not yet enabled until confirm.")
    public ResponseEntity<DashboardAuthService.TotpSetup> setup(@Valid @RequestBody ChallengeRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(auth.setupTotp(request.challenge()));
    }

    @PostMapping("/mfa/confirm")
    @Operation(summary="Confirm TOTP enrollment",description="Body: {challenge,code}. Returns access token and recovery codes once; refresh token is HttpOnly cookie.")
    public ResponseEntity<SessionResponse> confirm(@Valid @RequestBody ChallengeCodeRequest request,HttpServletRequest http) {
        var result=auth.confirmTotp(request.challenge(),request.code(),http.getRemoteAddr(),http.getHeader("User-Agent"));
        return session(result.session(),result.recoveryCodes());
    }

    @PostMapping("/mfa/verify")
    @Operation(summary="Complete two-factor login",description="Body: {challenge,code}; code may be six-digit TOTP or unused recovery code. Returns access token; refresh token is HttpOnly cookie.")
    public ResponseEntity<SessionResponse> verify(@Valid @RequestBody ChallengeCodeRequest request,HttpServletRequest http) {
        return session(auth.verifyTotp(request.challenge(),request.code(),http.getRemoteAddr(),http.getHeader("User-Agent")),List.of());
    }

    @PostMapping("/password-reset/request")
    @Operation(summary="Request password reset",description="Body: {email}. Always returns 202 for known/unknown accounts; a one-use link is emailed when eligible.")
    public ResponseEntity<Void> requestReset(@Valid @RequestBody EmailRequest request,HttpServletRequest http) {
        auth.requestReset(request.email(),http.getRemoteAddr());
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping("/password-reset/confirm")
    @Operation(summary="Reset password",description="Consumes one-use emailed token; body: {token,password}. Existing refresh sessions are revoked; MFA remains required.")
    public ResponseEntity<Void> reset(@Valid @RequestBody TokenPasswordRequest request) {
        auth.resetPassword(request.token(),request.password());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping("/refresh")
    @Operation(summary="Rotate browser session",description="Requires HttpOnly refresh cookie plus X-Dashboard-Request: 1; returns a fresh access token and rotated refresh cookie.")
    public ResponseEntity<SessionResponse> refresh(@CookieValue(value=COOKIE,required=false) String refresh,
                                                   @RequestHeader(value="X-Dashboard-Request",required=false) String marker,HttpServletRequest http) {
        requireMarker(marker);
        return session(auth.refresh(refresh,http.getRemoteAddr(),http.getHeader("User-Agent")),List.of());
    }

    @PostMapping("/logout")
    @Operation(summary="Logout browser session",description="Requires X-Dashboard-Request: 1. Invalidates refresh cookie; access JWT expires after at most 15 minutes.")
    public ResponseEntity<Void> logout(@CookieValue(value=COOKIE,required=false) String refresh,
                                       @RequestHeader(value="X-Dashboard-Request",required=false) String marker) {
        requireMarker(marker); auth.logout(refresh);
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE,cookie("",0).toString()).build();
    }

    @PostMapping("/logout-all")
    @Operation(summary="Global logout",description="Dashboard token required. Revokes every session of the calling user (all browsers/devices), including this one, effective within seconds.")
    public ResponseEntity<Void> logoutAll(@AuthenticationPrincipal Jwt jwt) {
        auth.logoutAll(UUID.fromString(jwt.getSubject()),TokenClaims.tenantUuid(jwt));
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE,cookie("",0).toString()).build();
    }

    @GetMapping("/me")
    @Operation(summary="Current dashboard user",description="Requires dashboard access token, not the service client_credentials token.")
    public DashboardAuthService.UserInfo me(@AuthenticationPrincipal Jwt jwt) {
        if(jwt==null || !"dashboard".equals(jwt.getClaimAsString("token_use"))) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return auth.userInfo(UUID.fromString(jwt.getSubject()));
    }

    @PostMapping("/invitations")
    @Operation(summary="Invite tenant dashboard user",description="Dashboard OWNER/ADMIN only (same rules as POST /api/v1/dashboard-users/invite). Body: {email,role}; invitation link is emailed, not returned.")
    public ResponseEntity<Void> invite(@AuthenticationPrincipal Jwt jwt,@Valid @RequestBody InviteRequest request) {
        users.invite(new DashboardUserService.Actor(UUID.fromString(jwt.getSubject()),TokenClaims.tenantUuid(jwt),
            DashboardRole.parse(jwt.getClaimAsString("role")).orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN)),null),request.email(),request.role());
        return ResponseEntity.accepted().build();
    }

    private ResponseEntity<SessionResponse> session(DashboardAuthService.Session session,List<String> recovery) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .header(HttpHeaders.SET_COOKIE,cookie(session.refreshToken(),7*24*60*60).toString())
            .body(new SessionResponse(session.accessToken(),session.expiresIn(),recovery));
    }
    private ResponseCookie cookie(String token,long age) {
        return ResponseCookie.from(COOKIE,token).httpOnly(true).secure(secureCookie).sameSite("Lax")
            .path("/api/v1/dashboard-auth").maxAge(age).build();
    }
    private static void requireMarker(String marker) {
        if (!"1".equals(marker)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }
    public record LoginRequest(@NotBlank @Email String email,@NotBlank String password) { }
    public record EmailRequest(@NotBlank @Email String email) { }
    public record TokenPasswordRequest(@NotBlank String token,@NotBlank @Size(min=12,max=64) String password) { }
    public record ChallengeRequest(@NotBlank String challenge) { }
    public record ChallengeCodeRequest(@NotBlank String challenge,@NotBlank String code) { }
    public record InviteRequest(@NotBlank @Email String email,@NotBlank String role) { }
    public record SessionResponse(String accessToken,int expiresIn,List<String> recoveryCodes) { }
}
