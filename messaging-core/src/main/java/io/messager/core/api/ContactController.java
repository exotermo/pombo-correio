package io.messager.core.api;

import io.messager.core.application.ContactRepository;
import io.messager.core.domain.Contact;
import io.messager.core.domain.ContactId;
import io.messager.core.domain.TenantId;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;

// W8 anti-spam/allowlist: lets a tenant see who has messaged them and decide, per contact,
// whether inbound from them should trigger callback automation. Same tenant-scoping shape as
// ChannelController — everything keyed off the JWT's tenant_id claim, never a path/body value.
@RestController
@RequestMapping("/api/v1/contacts")
public class ContactController {
    private final ContactRepository contacts;
    private final AuditRecorder audit;

    public ContactController(ContactRepository contacts, AuditRecorder audit) {
        this.contacts = contacts;
        this.audit = audit;
    }

    @GetMapping
    @Operation(summary = "List contacts", description = "Lists contacts observed for the authenticated tenant, including allowlist state.")
    public List<ContactResponse> list(@AuthenticationPrincipal Jwt jwt) {
        return contacts.findByTenantId(currentTenant(jwt)).stream().map(ContactResponse::from).toList();
    }

    @PostMapping("/{contactId}/allow")
    @Operation(summary = "Allow contact", description = "Enables callback automation for future inbound messages from this contact.")
    @ApiResponse(responseCode = "404", description = "Contact not found", content = @io.swagger.v3.oas.annotations.media.Content)
    public ContactResponse allow(@PathVariable UUID contactId, @AuthenticationPrincipal Jwt jwt) {
        return toggle(contactId, jwt, true);
    }

    @PostMapping("/{contactId}/block")
    @Operation(summary = "Block contact", description = "Disables callback automation while preserving inbound-message audit records.")
    @ApiResponse(responseCode = "404", description = "Contact not found", content = @io.swagger.v3.oas.annotations.media.Content)
    public ContactResponse block(@PathVariable UUID contactId, @AuthenticationPrincipal Jwt jwt) {
        return toggle(contactId, jwt, false);
    }

    private ContactResponse toggle(UUID contactId, Jwt jwt, boolean allowed) {
        TenantId tenantId = currentTenant(jwt);
        Contact updated = contacts.updateAllowed(new ContactId(contactId), tenantId, allowed)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "contact not found"));
        audit.record(jwt, allowed ? "CONTACT_ALLOWED" : "CONTACT_BLOCKED", "CONTACT", contactId, "Contact automation " + (allowed ? "allowed" : "blocked"));
        return ContactResponse.from(updated);
    }

    private static TenantId currentTenant(Jwt jwt) { return TokenClaims.tenant(jwt); }

    public record ContactResponse(String id, String channelType, String externalId, boolean allowed, String createdAt) {
        static ContactResponse from(Contact contact) {
            return new ContactResponse(contact.id().value().toString(), contact.channelType().name(),
                contact.externalId(), contact.allowed(), contact.createdAt().toString());
        }
    }
}
