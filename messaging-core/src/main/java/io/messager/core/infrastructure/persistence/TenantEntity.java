package io.messager.core.infrastructure.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "tenants")
public class TenantEntity {
    @Id public UUID id;
    public String name;
    @Column(name = "client_id") public String clientId;
    @Column(name = "client_secret_hash") public String clientSecretHash;
    @Column(name = "created_at") public Instant createdAt;

    protected TenantEntity() { }

    public TenantEntity(UUID id, String name, String clientId, String clientSecretHash, Instant createdAt) {
        this.id = id;
        this.name = name;
        this.clientId = clientId;
        this.clientSecretHash = clientSecretHash;
        this.createdAt = createdAt;
    }
}
