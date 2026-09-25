package io.messager.core.api;

import io.messager.core.application.AccessTokenIssuer;
import io.messager.core.application.IssueTokenUseCase;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;

// OAuth2 client_credentials token endpoint. Deliberately not behind the resource-server chain
// (see SecurityConfiguration) — clientId/clientSecret ARE the credential here, carried via
// HTTP Basic, same as any standard OAuth2 token endpoint.
@RestController
public class AuthController {
    private final IssueTokenUseCase issueToken;

    public AuthController(IssueTokenUseCase issueToken) {
        this.issueToken = issueToken;
    }

    @PostMapping(value = "/oauth/token", consumes = "application/x-www-form-urlencoded")
    @Operation(summary = "Emit OAuth2 client_credentials token", description = "Use HTTP Basic with the tenant clientId/clientSecret and grant_type=client_credentials.")
    @ApiResponse(responseCode = "200", description = "Bearer token issued")
    @ApiResponse(responseCode = "400", description = "Unsupported grant type", content = @io.swagger.v3.oas.annotations.media.Content)
    @ApiResponse(responseCode = "401", description = "Missing, malformed, or invalid client credentials", content = @io.swagger.v3.oas.annotations.media.Content)
    public TokenResponse token(@RequestParam("grant_type") String grantType, HttpServletRequest request) {
        if (!"client_credentials".equals(grantType)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unsupported grant_type");
        }
        String[] credentials = readBasicAuth(request);
        AccessTokenIssuer.IssuedToken token;
        try {
            token = issueToken.issue(credentials[0], credentials[1]);
        } catch (IssueTokenUseCase.InvalidClientException exception) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "invalid client_id or client_secret");
        }
        return new TokenResponse(token.value(), "Bearer", token.expiresInSeconds());
    }

    private static String[] readBasicAuth(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.regionMatches(true, 0, "Basic ", 0, 6)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "missing Basic authorization header");
        }
        String decoded;
        try {
            decoded = new String(Base64.getDecoder().decode(header.substring(6)), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "malformed Basic authorization header");
        }
        int separator = decoded.indexOf(':');
        if (separator < 0) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "malformed Basic authorization header");
        }
        return new String[] { decoded.substring(0, separator), decoded.substring(separator + 1) };
    }

    public record TokenResponse(String access_token, String token_type, long expires_in) { }
}
