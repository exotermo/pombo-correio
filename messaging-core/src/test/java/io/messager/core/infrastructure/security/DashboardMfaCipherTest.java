package io.messager.core.infrastructure.security;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class DashboardMfaCipherTest {
    @Test void ciphertextIsRandomizedAndBoundToUser() {
        var cipher = new DashboardMfaCipher("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
        byte[] owner = "user-1".getBytes(StandardCharsets.UTF_8);
        byte[] first = cipher.encrypt("TOTPSECRET", owner);
        byte[] second = cipher.encrypt("TOTPSECRET", owner);
        assertFalse(java.util.Arrays.equals(first, second));
        assertEquals("TOTPSECRET", cipher.decrypt(first, owner));
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(first, "user-2".getBytes(StandardCharsets.UTF_8)));
        first[12] ^= 1;
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(first, owner));
    }
}
