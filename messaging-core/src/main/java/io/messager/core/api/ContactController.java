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

    public record CreateContactRequest(@jakarta.validation.constraints.NotBlank String channelType,
                                       @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 255) String externalId) { }

    @PostMapping
    @Operation(summary = "Add contact", description = "Requires contacts:manage. Registers a contact before any message exchange "
        + "(e.g. a number that will receive notifications). It starts BLOCKED; allow it explicitly. WhatsApp/SMS numbers are digits "
        + "with country code (55 for Brazil), e-mail an address. Returns the existing contact when it is already known.")
    public org.springframework.http.ResponseEntity<ContactResponse> create(@jakarta.validation.Valid @RequestBody CreateContactRequest body,
                                                                          @AuthenticationPrincipal Jwt jwt) {
        io.messager.core.domain.ChannelType type;
        try { type = io.messager.core.domain.ChannelType.valueOf(body.channelType().trim().toUpperCase()); }
        catch (IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown channelType"); }
        String externalId = normalizeExternalId(type, body.externalId());
        TenantId tenantId = currentTenant(jwt);
        boolean existed = contacts.find(tenantId, type, externalId).isPresent();
        Contact contact = contacts.findOrCreate(tenantId, type, externalId);
        if (!existed) audit.record(jwt, "CONTACT_CREATED", "CONTACT", contact.id().value(), "Contact added manually (" + type + ")");
        return org.springframework.http.ResponseEntity.status(existed ? HttpStatus.OK : HttpStatus.CREATED).body(ContactResponse.from(contact));
    }

    /** Same shape the senders use: WhatsApp digits only (no +, spaces or @s.whatsapp.net), SMS E.164, e-mail lower-case. */
    static String normalizeExternalId(io.messager.core.domain.ChannelType type, String raw) {
        String v = raw.trim();
        String ok = switch (type) {
            case WHATSAPP -> {
                String digits = v.replaceAll("@s\\.whatsapp\\.net$", "").replaceAll("[\\s()+-]", "");
                yield digits.matches("[0-9]{8,15}") ? digits : null;
            }
            case SMS -> v.replaceAll("[\\s()-]", "").matches("\\+[1-9][0-9]{6,14}") ? v.replaceAll("[\\s()-]", "") : null;
            case EMAIL -> v.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+") ? v.toLowerCase() : null;
            default -> v.matches("[0-9A-Za-z@._:-]{1,255}") ? v : null;
        };
        if (ok == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid externalId for " + type);
        return ok;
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
