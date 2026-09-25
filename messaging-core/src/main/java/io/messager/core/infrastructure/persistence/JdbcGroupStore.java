package io.messager.core.infrastructure.persistence;

import io.messager.core.application.GroupRepository;
import io.messager.core.domain.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcGroupStore implements GroupRepository {
    private final JdbcTemplate jdbc;
    public JdbcGroupStore(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    public ContactGroup create(TenantId tenant, String name) {
        return jdbc.queryForObject("INSERT INTO messaging_core.groups(id,tenant_id,name,created_at) VALUES (?,?,?,?) RETURNING id,tenant_id,name,created_at",
            JdbcGroupStore::map, UUID.randomUUID(),tenant.value(),name,java.sql.Timestamp.from(Instant.now()));
    }
    public List<ContactGroup> findByTenant(TenantId tenant) {
        return jdbc.query("SELECT id,tenant_id,name,created_at FROM messaging_core.groups WHERE tenant_id=? ORDER BY name",JdbcGroupStore::map,tenant.value());
    }
    public Optional<ContactGroup> findById(UUID id, TenantId tenant) {
        return jdbc.query("SELECT id,tenant_id,name,created_at FROM messaging_core.groups WHERE id=? AND tenant_id=?",JdbcGroupStore::map,id,tenant.value()).stream().findFirst();
    }
    public ContactGroup rename(UUID id,TenantId tenant,String name) {
        return jdbc.query("UPDATE messaging_core.groups SET name=? WHERE id=? AND tenant_id=? RETURNING id,tenant_id,name,created_at",JdbcGroupStore::map,name,id,tenant.value()).stream().findFirst().orElse(null);
    }
    public boolean delete(UUID id,TenantId tenant) { return jdbc.update("DELETE FROM messaging_core.groups WHERE id=? AND tenant_id=?",id,tenant.value())>0; }
    public boolean addMember(UUID id,TenantId tenant,ContactId contact) {
        return jdbc.update("""
            INSERT INTO messaging_core.group_members(group_id,contact_id)
            SELECT g.id,c.id FROM messaging_core.groups g JOIN messaging_core.contacts c ON c.tenant_id=g.tenant_id
            WHERE g.id=? AND g.tenant_id=? AND c.id=? ON CONFLICT DO NOTHING
            """,id,tenant.value(),contact.value())>0;
    }
    public boolean removeMember(UUID id,TenantId tenant,ContactId contact) {
        return jdbc.update("DELETE FROM messaging_core.group_members gm USING messaging_core.groups g WHERE gm.group_id=g.id AND g.id=? AND g.tenant_id=? AND gm.contact_id=?",id,tenant.value(),contact.value())>0;
    }
    public List<ContactId> members(UUID id,TenantId tenant) {
        return jdbc.query("SELECT gm.contact_id FROM messaging_core.group_members gm JOIN messaging_core.groups g ON g.id=gm.group_id WHERE g.id=? AND g.tenant_id=? ORDER BY gm.contact_id",(rs,row)->new ContactId(rs.getObject(1,UUID.class)),id,tenant.value());
    }
    private static ContactGroup map(ResultSet rs,int row) throws SQLException {
        return new ContactGroup(rs.getObject("id",UUID.class),new TenantId(rs.getObject("tenant_id",UUID.class)),rs.getString("name"),rs.getTimestamp("created_at").toInstant());
    }
}
