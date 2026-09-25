package io.messager.core.api;

import io.messager.core.application.ApiProblem;
import io.messager.core.application.AuditEventRepository;
import io.messager.core.domain.AuditEvent;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/audit-events")
public class AuditController {
    private static final int EXPORT_LIMIT = 5000;
    private static final Set<String> RESULTS = Set.of("SUCCESS", "FAILURE", "DENIED");
    private final AuditEventRepository events;

    public AuditController(AuditEventRepository events) { this.events = events; }

    @GetMapping
    @Operation(summary = "List audit events",
        description = "Tenant-scoped, append-only trail, newest first. Filters: from/to (ISO-8601), action, actor, integrationId, resourceType, resourceId, result (SUCCESS|FAILURE|DENIED), requestId, q (free text). Pagination: page, size<=100 (legacy alias: limit). Total in X-Total-Count. Requires audit:read.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Events"), @ApiResponse(responseCode = "400", description = "validation_error", content = @Content),
        @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content), @ApiResponse(responseCode = "403", description = "forbidden", content = @Content),
        @ApiResponse(responseCode = "429", description = "rate_limited", content = @Content)})
    public ResponseEntity<List<AuditResponse>> list(@AuthenticationPrincipal Jwt jwt,
                                                    @RequestParam(required = false) Integer limit, @RequestParam(required = false) Integer page,
                                                    @RequestParam(required = false) Integer size, @RequestParam(required = false) String from,
                                                    @RequestParam(required = false) String to, @RequestParam(required = false) String action,
                                                    @RequestParam(required = false) String actor, @RequestParam(required = false) String integrationId,
                                                    @RequestParam(required = false) String resourceType, @RequestParam(required = false) String resourceId,
                                                    @RequestParam(required = false) String result, @RequestParam(required = false) String requestId,
                                                    @RequestParam(required = false, name = "q") String text) {
        Paging paging = Paging.of(page, size != null ? size : limit != null ? limit : Integer.valueOf(Paging.MAX_SIZE), null, Map.of("createdAt", "created_at"), "createdAt", false);
        var found = events.search(TokenClaims.tenant(jwt), filter(from, to, action, actor, integrationId, resourceType, resourceId, result, requestId, text), paging.page(), paging.size());
        return paging.respond(found.items().stream().map(AuditResponse::from).toList(), found.total());
    }

    @GetMapping("/export")
    @Operation(summary = "Export audit events", description = "Same filters as the list; format=csv|json (default json). At most " + EXPORT_LIMIT + " newest rows. Requires audit:read.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Attachment"), @ApiResponse(responseCode = "400", description = "validation_error", content = @Content),
        @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content), @ApiResponse(responseCode = "403", description = "forbidden", content = @Content)})
    public ResponseEntity<byte[]> export(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "json") String format,
                                         @RequestParam(required = false) String from, @RequestParam(required = false) String to,
                                         @RequestParam(required = false) String action, @RequestParam(required = false) String actor,
                                         @RequestParam(required = false) String integrationId, @RequestParam(required = false) String resourceType,
                                         @RequestParam(required = false) String resourceId, @RequestParam(required = false) String result,
                                         @RequestParam(required = false) String requestId, @RequestParam(required = false, name = "q") String text) {
        if (!format.equals("csv") && !format.equals("json")) throw new ApiProblem(HttpStatus.BAD_REQUEST, "validation_error", "format must be csv or json");
        var found = events.search(TokenClaims.tenant(jwt), filter(from, to, action, actor, integrationId, resourceType, resourceId, result, requestId, text), 0, EXPORT_LIMIT);
        List<AuditResponse> rows = found.items().stream().map(AuditResponse::from).toList();
        byte[] body;
        MediaType type;
        if (format.equals("csv")) { body = toCsv(rows).getBytes(StandardCharsets.UTF_8); type = MediaType.parseMediaType("text/csv;charset=UTF-8"); }
        else {
            try { body = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules().writeValueAsBytes(rows); }
            catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException(e); }
            type = MediaType.APPLICATION_JSON;
        }
        return ResponseEntity.ok().contentType(type)
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"audit-events." + format + "\"").header("X-Total-Count", Long.toString(found.total()))
            .body(body);
    }

    static String toCsv(List<AuditResponse> rows) {
        StringBuilder out = new StringBuilder("id,createdAt,action,result,actorId,integrationId,resourceType,resourceId,requestId,ip,details,error\r\n");
        for (AuditResponse r : rows) {
            String[] cells = {r.id(), r.createdAt(), r.action(), r.result(), r.actorId(), r.integrationId(), r.resourceType(), r.resourceId(), r.requestId(), r.ip(), r.details(), r.error()};
            for (int i = 0; i < cells.length; i++) { if (i > 0) out.append(','); out.append(csv(cells[i])); }
            out.append("\r\n");
        }
        return out.toString();
    }

    /** RFC 4180 quoting plus neutralisation of spreadsheet formula injection (=, +, -, @ prefixes). */
    static String csv(String value) {
        if (value == null) return "";
        String v = value;
        if (!v.isEmpty() && "=+-@\t\r".indexOf(v.charAt(0)) >= 0) v = "'" + v;
        return "\"" + v.replace("\"", "\"\"") + "\"";
    }

    private static AuditEventRepository.Filter filter(String from, String to, String action, String actor, String integrationId, String resourceType,
                                                       String resourceId, String result, String requestId, String text) {
        if (integrationId != null && !integrationId.isBlank()) {
            try { UUID.fromString(integrationId); } catch (IllegalArgumentException e) { throw new ApiProblem(HttpStatus.BAD_REQUEST, "validation_error", "integrationId must be a UUID"); }
        }
        if (result != null && !result.isBlank() && !RESULTS.contains(result)) throw new ApiProblem(HttpStatus.BAD_REQUEST, "validation_error", "result must be SUCCESS, FAILURE or DENIED");
        return new AuditEventRepository.Filter(instant(from, "from"), instant(to, "to"), blank(action), blank(actor), blank(integrationId), blank(resourceType),
            blank(resourceId), blank(result), blank(requestId), blank(text));
    }

    private static Instant instant(String value, String name) {
        if (value == null || value.isBlank()) return null;
        try { return Instant.parse(value.trim()); }
        catch (DateTimeParseException e) { throw new ApiProblem(HttpStatus.BAD_REQUEST, "validation_error", name + " must be an ISO-8601 instant"); }
    }

    private static String blank(String value) { return value == null || value.isBlank() ? null : value.trim(); }

    public record AuditResponse(String id, String action, String resourceType, String resourceId, String actorId, String details, String createdAt,
                                String integrationId, String result, String requestId, String ip, String error) {
        static AuditResponse from(AuditEvent event) {
            return new AuditResponse(event.id().toString(), event.action(), event.resourceType(), event.resourceId(), event.actorId(), event.details(),
                event.createdAt().toString(), event.integrationId(), event.result(), event.requestId(), event.ip(), event.error());
        }
    }
}
