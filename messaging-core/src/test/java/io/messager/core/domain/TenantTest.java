package io.messager.core.domain;

import java.time.Instant;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TenantTest {

    @Test
    void rejectsBlankName() {
        assertThrows(IllegalArgumentException.class,
            () -> new Tenant(TenantId.newId(), " ", "client-1", "hash", Instant.now()));
    }

    @Test
    void rejectsBlankClientId() {
        assertThrows(IllegalArgumentException.class,
            () -> new Tenant(TenantId.newId(), "Acme", " ", "hash", Instant.now()));
    }

    @Test
    void rejectsBlankClientSecretHash() {
        assertThrows(IllegalArgumentException.class,
            () -> new Tenant(TenantId.newId(), "Acme", "client-1", " ", Instant.now()));
    }

    @Test
    void acceptsValidTenant() {
        Tenant t = new Tenant(TenantId.newId(), "Acme", "client-1", "hash", Instant.now());
        assertEquals("Acme", t.name());
    }
}
