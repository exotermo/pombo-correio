package io.messager.core.infrastructure.web;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class AuditSanitizerTest {
    @Test void redactsSecretsAndTokens() {
        String out = AuditSanitizer.sanitize("client_secret=abc123 password: hunter2 Bearer eyJabc.def.ghi token=xyz", 1000);
        assertFalse(out.contains("abc123")); assertFalse(out.contains("hunter2")); assertFalse(out.contains("xyz"));
        assertTrue(out.contains("[redacted]"));
    }
    @Test void redactsJwtsAndTruncates() {
        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.abcdefghijklmnop";
        assertFalse(AuditSanitizer.sanitize("see " + jwt, 100).contains("eyJhbGci"));
        assertEquals(10, AuditSanitizer.sanitize("a".repeat(50), 10).length());
        assertNull(AuditSanitizer.sanitize(null, 10));
    }
}
