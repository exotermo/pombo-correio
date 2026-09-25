package io.messager.core.infrastructure.security;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class DashboardTotpTest {
    private final DashboardTotp totp = new DashboardTotp();

    @Test void matchesRfc6238Sha1VectorAndRejectsReplay() {
        // RFC 6238, T=59s, SHA-1/8 digits=94287082; six-digit truncation=287082.
        String secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";
        assertEquals("287082", totp.code(secret, 1));
        assertEquals(1, totp.matchingCounter(secret, "287082", 0, 59));
        assertEquals(-1, totp.matchingCounter(secret, "287082", 1, 59));
    }

    @Test void generatesBase32Secret() {
        assertTrue(totp.newSecret().matches("[A-Z2-7]{32}"));
    }
}
