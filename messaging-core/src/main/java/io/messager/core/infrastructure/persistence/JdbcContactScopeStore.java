package io.messager.core.infrastructure.persistence;

import io.messager.core.application.ContactScopeRepository;
import io.messager.core.domain.*;
import java.util.EnumSet;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class JdbcContactScopeStore implements ContactScopeRepository {
    private final JdbcTemplate jdbc;
    public JdbcContactScopeStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    public Set<ContactScope> find(ContactId id, TenantId tenant) {
        Set<ContactScope> result = EnumSet.noneOf(ContactScope.class);
        jdbc.query("SELECT s.scope FROM messaging_core.contact_scopes s JOIN messaging_core.contacts c ON c.id=s.contact_id WHERE c.id=? AND c.tenant_id=?",
            (rs, row) -> ContactScope.valueOf(rs.getString(1)), id.value(), tenant.value()).forEach(result::add);
        return Set.copyOf(result);
    }
    @Transactional
    public Set<ContactScope> replace(ContactId id, TenantId tenant, Set<ContactScope> scopes) {
        // Lock the tenant-owned contact so concurrent replacements serialize.
        var exists = jdbc.query("SELECT id FROM messaging_core.contacts WHERE id=? AND tenant_id=? FOR UPDATE",
            (rs, row) -> rs.getObject(1), id.value(), tenant.value());
        if (exists.isEmpty()) throw new ContactNotFoundException();
        jdbc.update("DELETE FROM messaging_core.contact_scopes WHERE contact_id=?", id.value());
        for (ContactScope scope : scopes) {
            jdbc.update("INSERT INTO messaging_core.contact_scopes(contact_id,scope) VALUES (?,?)", id.value(), scope.name());
        }
        return Set.copyOf(scopes);
    }
    public static class ContactNotFoundException extends RuntimeException { }
}
