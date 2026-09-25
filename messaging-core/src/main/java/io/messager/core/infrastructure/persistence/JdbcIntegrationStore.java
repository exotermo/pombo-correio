package io.messager.core.infrastructure.persistence;

import io.messager.core.application.IntegrationRepository;
import io.messager.core.domain.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import io.messager.core.infrastructure.web.AuditSanitizer;
import io.messager.core.infrastructure.web.RequestMetadata;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcIntegrationStore implements IntegrationRepository {
    private final JdbcTemplate jdbc;
    public JdbcIntegrationStore(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    @Override public Integration save(Integration i, String secretHash, boolean rotate) {
        jdbc.update("""
            INSERT INTO messaging_core.integrations(id,tenant_id,slug,name,description,integration_type,icon_key,homepage_url,webhook_url,status,client_id,created_at,updated_at,last_seen_at,disabled_at)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name,description=EXCLUDED.description,icon_key=EXCLUDED.icon_key,homepage_url=EXCLUDED.homepage_url,webhook_url=EXCLUDED.webhook_url,status=EXCLUDED.status,updated_at=EXCLUDED.updated_at,last_seen_at=EXCLUDED.last_seen_at,disabled_at=EXCLUDED.disabled_at
            """,i.id(),i.tenantId().value(),i.slug(),i.name(),i.description(),i.integrationType().name(),i.iconKey(),i.homepageUrl(),i.webhookUrl(),i.status().name(),i.clientId(),Timestamp.from(i.createdAt()),Timestamp.from(i.updatedAt()),i.lastSeenAt()==null?null:Timestamp.from(i.lastSeenAt()),i.disabledAt()==null?null:Timestamp.from(i.disabledAt()));
        jdbc.update("DELETE FROM messaging_core.integration_scopes WHERE integration_id=?",i.id());
        for(String scope:i.scopes()) jdbc.update("INSERT INTO messaging_core.integration_scopes(integration_id,scope) VALUES (?,?)",i.id(),scope);
        if(secretHash!=null) jdbc.update("INSERT INTO messaging_core.integration_credentials(integration_id,client_secret_hash,created_at,rotated_at) VALUES (?,?,now(),?) ON CONFLICT (integration_id) DO UPDATE SET client_secret_hash=EXCLUDED.client_secret_hash,rotated_at=EXCLUDED.rotated_at",i.id(),secretHash,rotate?Timestamp.from(Instant.now()):null);
        return i;
    }
    @Override public Optional<Integration> findByIdForTenant(UUID id,TenantId tenant) { return query("WHERE i.id=? AND i.tenant_id=?",id,tenant.value()).stream().findFirst(); }
    @Override public Optional<Integration> findByClientId(String clientId) { return query("WHERE i.client_id=?",clientId).stream().findFirst(); }
    @Override public List<Integration> findByTenantId(TenantId tenant) { return query("WHERE i.tenant_id=?",tenant.value()); }
    @Override public Optional<String> secretHashByClientId(String clientId) { return jdbc.query("SELECT c.client_secret_hash FROM messaging_core.integration_credentials c JOIN messaging_core.integrations i ON i.id=c.integration_id WHERE i.client_id=? AND i.status='ACTIVE'",(rs,row)->rs.getString(1),clientId).stream().findFirst(); }
    @Override public boolean slugExists(TenantId tenant,String slug) { return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM messaging_core.integrations WHERE tenant_id=? AND slug=?)",Boolean.class,tenant.value(),slug)); }
    @Override public void deleteSecret(UUID id) { jdbc.update("DELETE FROM messaging_core.integration_credentials WHERE integration_id=?",id); }
    @Override public void appendEvent(UUID id,String type,String result,String details) { jdbc.update("INSERT INTO messaging_core.integration_events(id,integration_id,event_type,result,details,request_id,created_at) VALUES (?,?,?,?,?,?,now())",UUID.randomUUID(),id,type,result,AuditSanitizer.sanitize(details==null?"":details,1000),RequestMetadata.requestId()); }
    @Override public Paged<Integration> search(TenantId tenant,String status,String text,String sortColumn,boolean asc,int page,int size) {
        StringBuilder where=new StringBuilder("WHERE i.tenant_id=?"); List<Object> args=new java.util.ArrayList<>(); args.add(tenant.value());
        if(status!=null) { where.append(" AND i.status=?"); args.add(status); }
        if(text!=null) { where.append(" AND (i.name ILIKE ? OR i.slug ILIKE ?)"); String like="%"+text.replace("\\","\\\\").replace("%","\\%").replace("_","\\_")+"%"; args.add(like); args.add(like); }
        Long total=jdbc.queryForObject("SELECT count(*) FROM messaging_core.integrations i "+where,Long.class,args.toArray());
        List<Object> pageArgs=new java.util.ArrayList<>(args); pageArgs.add(size); pageArgs.add((long)page*size);
        List<Integration> items=jdbc.query("SELECT i.* FROM messaging_core.integrations i "+where+" ORDER BY "+sortColumn+(asc?" ASC":" DESC")+", i.id LIMIT ? OFFSET ?",(rs,row)->map(rs),pageArgs.toArray());
        return new Paged<>(items,total==null?0:total);
    }
    @Override public Map<UUID,Stats> stats(List<UUID> ids) {
        if(ids.isEmpty()) return Map.of();
        String marks=String.join(",",java.util.Collections.nCopies(ids.size(),"?"));
        Map<UUID,Stats> out=new HashMap<>();
        jdbc.query("SELECT integration_id,count(*) AS events,count(*) FILTER (WHERE result<>'SUCCESS') AS failures,max(created_at) AS last_at FROM messaging_core.integration_events WHERE integration_id IN ("+marks+") GROUP BY integration_id",
            rs->{ Timestamp last=rs.getTimestamp("last_at"); out.put(rs.getObject("integration_id",UUID.class),new Stats(rs.getLong("events"),rs.getLong("failures"),last==null?null:last.toInstant())); },ids.toArray());
        return out;
    }
    @Override public Paged<Event> events(UUID id,TenantId tenant,int page,int size) {
        Long total=jdbc.queryForObject("SELECT count(*) FROM messaging_core.integration_events e JOIN messaging_core.integrations i ON i.id=e.integration_id WHERE e.integration_id=? AND i.tenant_id=?",Long.class,id,tenant.value());
        List<Event> items=jdbc.query("SELECT e.id,e.event_type,e.result,e.details,e.request_id,e.created_at FROM messaging_core.integration_events e JOIN messaging_core.integrations i ON i.id=e.integration_id WHERE e.integration_id=? AND i.tenant_id=? ORDER BY e.created_at DESC,e.id LIMIT ? OFFSET ?",
            (rs,row)->new Event(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getTimestamp(6).toInstant()),id,tenant.value(),size,(long)page*size);
        return new Paged<>(items,total==null?0:total);
    }
    @Override public long countEvents(UUID id) { return jdbc.queryForObject("SELECT count(*) FROM messaging_core.integration_events WHERE integration_id=?",Long.class,id); }
    private List<Integration> query(String where,Object... args) { return jdbc.query("SELECT i.* FROM messaging_core.integrations i "+where+" ORDER BY i.created_at DESC",(rs,row)->map(rs,args),args); }
    private Integration map(ResultSet rs,Object... ignored) throws SQLException { UUID id=rs.getObject("id",UUID.class); Set<String> scopes=new HashSet<>(jdbc.query("SELECT scope FROM messaging_core.integration_scopes WHERE integration_id=?",(r,n)->r.getString(1),id)); Timestamp last=rs.getTimestamp("last_seen_at"), disabled=rs.getTimestamp("disabled_at"); return new Integration(id,new TenantId(rs.getObject("tenant_id",UUID.class)),rs.getString("slug"),rs.getString("name"),rs.getString("description"),IntegrationType.valueOf(rs.getString("integration_type")),rs.getString("icon_key"),rs.getString("homepage_url"),rs.getString("webhook_url"),IntegrationStatus.valueOf(rs.getString("status")),rs.getString("client_id"),scopes,rs.getTimestamp("created_at").toInstant(),rs.getTimestamp("updated_at").toInstant(),last==null?null:last.toInstant(),disabled==null?null:disabled.toInstant()); }
}
