package io.messager.core.api;

import io.messager.core.application.ContactRepository;
import io.messager.core.application.ContactScopeRepository;
import io.messager.core.domain.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@org.springframework.web.bind.annotation.RequestMapping("/api/v1/contacts/{contactId}/scopes")
public class ContactScopeController {
    private final ContactRepository contacts;
    private final ContactScopeRepository scopes;
    private final AuditRecorder audit;
    public ContactScopeController(ContactRepository contacts, ContactScopeRepository scopes, AuditRecorder audit) { this.contacts=contacts; this.scopes=scopes; this.audit=audit; }
    @GetMapping
    @Operation(summary="Get contact scopes", description="Tenant-scoped configured grants. Contact.allowed=false still blocks inbound automation.", responses={@ApiResponse(responseCode="200", description="Example: [\"AUTOMATION_INBOUND\"]"), @ApiResponse(responseCode="404", description="not_found {code,message}")})
    public Set<ContactScope> get(@PathVariable UUID contactId, @AuthenticationPrincipal Jwt jwt) {
        var tenant = tenant(jwt); var id = new ContactId(contactId); requireContact(id, tenant); return scopes.find(id, tenant);
    }
    @PutMapping
    @Operation(summary="Replace contact scopes", description="Replaces all grants atomically. Example body: {\"scopes\":[\"AUTOMATION_INBOUND\",\"BROADCAST\"]}. An empty list revokes all.", responses={@ApiResponse(responseCode="200", description="Example: [\"AUTOMATION_INBOUND\",\"BROADCAST\"]"), @ApiResponse(responseCode="400", description="validation_error {code,message}"), @ApiResponse(responseCode="404", description="not_found {code,message}")})
    public Set<ContactScope> replace(@PathVariable UUID contactId, @Valid @org.springframework.web.bind.annotation.RequestBody ScopeRequest request, @AuthenticationPrincipal Jwt jwt) {
        var tenant=tenant(jwt); var id=new ContactId(contactId); requireContact(id,tenant); var replaced=scopes.replace(id,tenant,Set.copyOf(request.scopes())); audit.record(jwt,"CONTACT_SCOPES_REPLACED","CONTACT",contactId,"Contact scopes replaced: "+replaced); return replaced;
    }
    private void requireContact(ContactId id, TenantId tenant) {
        if (contacts.findById(id).filter(c -> c.tenantId().equals(tenant)).isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"contact not found");
    }
    private static TenantId tenant(Jwt jwt) { return TokenClaims.tenant(jwt); }
    public record ScopeRequest(@NotNull Set<@NotNull ContactScope> scopes) { }
}
