package io.messager.core.infrastructure.persistence;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "channel_identities")
public class ChannelIdentityEntity {
    @Id public UUID id;
    @Column(name = "tenant_id") public UUID tenantId;
    @Column(name = "channel_type") public String channelType;
    @Column(name = "external_ref") public String externalRef;
    public String status;
    @Column(name = "created_at") public Instant createdAt;
    @Column(name = "paired_at") public Instant pairedAt;
    @Version public long version;

    protected ChannelIdentityEntity() { }

    public ChannelIdentityEntity(UUID id, UUID tenantId, String channelType, String externalRef,
                                  String status, Instant createdAt, Instant pairedAt, long version) {
        this.id = id;
        this.tenantId = tenantId;
        this.channelType = channelType;
        this.externalRef = externalRef;
        this.status = status;
        this.createdAt = createdAt;
        this.pairedAt = pairedAt;
        this.version = version;
    }
}
