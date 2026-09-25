package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import io.messager.core.infrastructure.security.ChannelCredentialCipher;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class ChannelCredentialCipherTest {
    @Test void encryptsWithRandomNonceAndRejectsTampering() {
        var cipher=new ChannelCredentialCipher(Base64.getEncoder().encodeToString(new byte[32]));
        byte[] first=cipher.encrypt("123456:SECRET");
        byte[] second=cipher.encrypt("123456:SECRET");
        assertFalse(java.util.Arrays.equals(first,second));
        assertEquals("123456:SECRET",cipher.decrypt(first));
        first[first.length-1]^=1;
        assertThrows(IllegalStateException.class,()->cipher.decrypt(first));
    }
    @Test void missingKeyNeverStoresPlaintext() {
        var cipher=new ChannelCredentialCipher("");
        assertThrows(IllegalStateException.class,()->cipher.encrypt("secret"));
    }
}
