package io.messager.core.api;

import io.messager.core.infrastructure.printing.IppPrinterClient;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/printers")
public class NetworkPrinterController {
    private final JdbcTemplate jdbc;
    private final IppPrinterClient ipp;
    private final AuditRecorder audit;
    public NetworkPrinterController(JdbcTemplate jdbc,IppPrinterClient ipp,AuditRecorder audit) { this.jdbc=jdbc; this.ipp=ipp; this.audit=audit; }
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary="Register IPP printer",description="Body: {name,ippUri}. Host must be in the server-side messaging.printers.allowed-hosts list; the printer must advertise PDF support. No raw TCP/9100.")
    @ApiResponse(responseCode="201",description="Printer registered")
    @ApiResponse(responseCode="400",description="validation_error {code,message}")
    @ApiResponse(responseCode="403",description="Dashboard ADMIN or printers:manage scope required")
    @ApiResponse(responseCode="502",description="channel_external_unavailable {code,message}")
    public Printer register(@AuthenticationPrincipal Jwt jwt,@Valid @RequestBody Register request) {
        ipp.validate(request.ippUri());
        UUID id=UUID.randomUUID(),tenant=tenant(jwt);
        jdbc.update("INSERT INTO messaging_core.network_printers(id,tenant_id,name,ipp_uri) VALUES (?,?,?,?)",id,tenant,request.name(),request.ippUri());
        audit.record(jwt,"PRINTER_CREATED","PRINTER",id,"Printer registered");
        return get(id,jwt);
    }
    @GetMapping
    @Operation(summary="List network printers",description="Returns only printers belonging to the authenticated tenant.")
    @ApiResponse(responseCode="200",description="Tenant printer list")
    public List<Printer> list(@AuthenticationPrincipal Jwt jwt) {
        return jdbc.query("SELECT id,name,ipp_uri,created_at FROM messaging_core.network_printers WHERE tenant_id=? ORDER BY name",
            (rs,row)->new Printer(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getTimestamp(4).toInstant()),tenant(jwt));
    }
    @GetMapping("/{id}")
    @Operation(summary="Get network printer",description="Tenant-scoped printer configuration; no password is stored.")
    @ApiResponse(responseCode="200",description="Printer configuration")
    @ApiResponse(responseCode="404",description="Printer not found in this tenant")
    public Printer get(@PathVariable UUID id,@AuthenticationPrincipal Jwt jwt) {
        return jdbc.query("SELECT id,name,ipp_uri,created_at FROM messaging_core.network_printers WHERE id=? AND tenant_id=?",
            (rs,row)->new Printer(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getTimestamp(4).toInstant()),id,tenant(jwt))
            .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary="Remove printer configuration",description="Removes only the tenant's saved destination; does not delete jobs already accepted by the device.")
    @ApiResponse(responseCode="204",description="Removed")
    @ApiResponse(responseCode="403",description="Dashboard ADMIN or printers:manage scope required")
    @ApiResponse(responseCode="404",description="Printer not found in this tenant")
    public void delete(@PathVariable UUID id,@AuthenticationPrincipal Jwt jwt) {
        if(jdbc.update("DELETE FROM messaging_core.network_printers WHERE id=? AND tenant_id=?",id,tenant(jwt))==0)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        audit.record(jwt,"PRINTER_DELETED","PRINTER",id,"Printer configuration removed");
    }
    @PostMapping("/{id}/test-print")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary="Print a test page",description="Submits one fixed PDF test page through IPP. This is a physical action and requires dashboard ADMIN or service credentials.")
    @ApiResponse(responseCode="202",description="Printer accepted the job; physical completion is not tracked")
    @ApiResponse(responseCode="403",description="Dashboard ADMIN or printers:manage scope required")
    @ApiResponse(responseCode="404",description="Tenant printer not found")
    @ApiResponse(responseCode="502",description="channel_external_unavailable {code,message}")
    public void testPrint(@PathVariable UUID id,@AuthenticationPrincipal Jwt jwt) {
        ipp.testPrint(get(id,jwt).ippUri());
        audit.record(jwt,"PRINTER_TEST_PRINT","PRINTER",id,"Test page submitted");
    }
    private static UUID tenant(Jwt jwt) { return TokenClaims.tenantUuid(jwt); }
    public record Register(@NotBlank @Size(max=120) String name,@NotBlank @Size(max=512) String ippUri) { }
    public record Printer(UUID id,String name,String ippUri,Instant createdAt) { }
}
