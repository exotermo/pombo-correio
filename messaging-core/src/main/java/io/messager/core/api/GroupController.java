package io.messager.core.api;

import io.messager.core.application.GroupRepository;
import io.messager.core.application.ContactRepository;
import io.messager.core.domain.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/groups")
public class GroupController {
    private final GroupRepository groups;
    private final ContactRepository contacts;
    private final AuditRecorder audit;
    public GroupController(GroupRepository groups, ContactRepository contacts, AuditRecorder audit) { this.groups=groups; this.contacts=contacts; this.audit=audit; }

    @PostMapping @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary="Create group",description="Example request: {\"name\":\"Equipe\"}. Response: {id,tenantId,name,createdAt}.",responses={@ApiResponse(responseCode="201",description="Group created"),@ApiResponse(responseCode="400",description="validation_error {code,message}"),@ApiResponse(responseCode="409",description="group_name_conflict {code,message}")})
    public ContactGroup create(@Valid @RequestBody NameRequest request,@AuthenticationPrincipal Jwt jwt) { var group=groups.create(tenant(jwt),request.name()); audit.record(jwt,"GROUP_CREATED","GROUP",group.id(),"Group created"); return group; }

    @GetMapping
    @Operation(summary="List groups",description="Lists groups owned by the JWT tenant. Response: [{id,tenantId,name,createdAt}].",responses={@ApiResponse(responseCode="200",description="Tenant groups")})
    public List<ContactGroup> list(@AuthenticationPrincipal Jwt jwt) { return groups.findByTenant(tenant(jwt)); }

    @PatchMapping("/{id}")
    @Operation(summary="Rename group",description="Example request: {\"name\":\"Equipe A\"}. Response: {id,tenantId,name,createdAt}.",responses={@ApiResponse(responseCode="200",description="Renamed group"),@ApiResponse(responseCode="404",description="not_found {code,message}"),@ApiResponse(responseCode="409",description="group_name_conflict {code,message}")})
    public ContactGroup rename(@PathVariable UUID id,@Valid @RequestBody NameRequest request,@AuthenticationPrincipal Jwt jwt) {
        var group=groups.rename(id,tenant(jwt),request.name()); if(group==null) throw notFound(); audit.record(jwt,"GROUP_RENAMED","GROUP",id,"Group renamed"); return group;
    }

    @DeleteMapping("/{id}") @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary="Delete group",description="Deletes group and its membership rows, leaving contacts intact.",responses={@ApiResponse(responseCode="204",description="Deleted"),@ApiResponse(responseCode="404",description="not_found {code,message}")})
    public void delete(@PathVariable UUID id,@AuthenticationPrincipal Jwt jwt) { if(!groups.delete(id,tenant(jwt))) throw notFound(); audit.record(jwt,"GROUP_DELETED","GROUP",id,"Group deleted"); }

    @GetMapping("/{id}/members")
    @Operation(summary="List group members",description="Response: array of contact UUIDs, e.g. [\"00000000-0000-0000-0000-000000000001\"].",responses={@ApiResponse(responseCode="200",description="Contact ids"),@ApiResponse(responseCode="404",description="not_found {code,message}")})
    public List<UUID> members(@PathVariable UUID id,@AuthenticationPrincipal Jwt jwt) { var tenant=tenant(jwt); requireGroup(id,tenant); return groups.members(id,tenant).stream().map(ContactId::value).toList(); }

    @PostMapping("/{id}/members") @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary="Add group member",description="Example request: {\"contactId\":\"UUID\"}. Contact must belong to same tenant. Duplicate membership is idempotent.",responses={@ApiResponse(responseCode="201",description="Member added or already present"),@ApiResponse(responseCode="404",description="not_found {code,message}")})
    public void add(@PathVariable UUID id,@Valid @RequestBody MemberRequest request,@AuthenticationPrincipal Jwt jwt) { var tenant=tenant(jwt); requireGroup(id,tenant); requireContact(request.contactId(),tenant); groups.addMember(id,tenant,new ContactId(request.contactId())); audit.record(jwt,"GROUP_MEMBER_ADDED","GROUP",id,"Contact "+request.contactId()+" added"); }

    @DeleteMapping("/{id}/members/{contactId}") @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary="Remove group member",description="Removes contact from tenant group without deleting contact.",responses={@ApiResponse(responseCode="204",description="Removed"),@ApiResponse(responseCode="404",description="not_found {code,message}")})
    public void remove(@PathVariable UUID id,@PathVariable UUID contactId,@AuthenticationPrincipal Jwt jwt) { var tenant=tenant(jwt); requireGroup(id,tenant); if(!groups.removeMember(id,tenant,new ContactId(contactId))) throw notFound(); audit.record(jwt,"GROUP_MEMBER_REMOVED","GROUP",id,"Contact "+contactId+" removed"); }

    private void requireGroup(UUID id,TenantId tenant) { if(groups.findById(id,tenant).isEmpty()) throw notFound(); }
    private void requireContact(UUID id,TenantId tenant) { if(contacts.findById(new ContactId(id)).filter(c -> c.tenantId().equals(tenant)).isEmpty()) throw notFound(); }
    private static ResponseStatusException notFound() { return new ResponseStatusException(HttpStatus.NOT_FOUND,"group not found"); }
    private static TenantId tenant(Jwt jwt) { return TokenClaims.tenant(jwt); }
    public record NameRequest(@NotBlank @Size(max=200) String name) { }
    public record MemberRequest(@NotNull UUID contactId) { }
}
