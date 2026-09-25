package io.messager.core.infrastructure.security;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class DashboardMfaCipher {
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();
    public DashboardMfaCipher(@Value("${messaging.dashboard-auth.mfa-key:}") String encoded) {
        if (encoded.isBlank()) { key = null; return; }
        byte[] bytes = Base64.getDecoder().decode(encoded);
        if (bytes.length != 32) throw new IllegalArgumentException("dashboard MFA key must be 32 bytes in Base64");
        key = new SecretKeySpec(bytes, "AES");
    }
    public boolean configured() { return key != null; }
    public byte[] encrypt(String value, byte[] aad) {
        if (key == null) throw new IllegalStateException("dashboard MFA key is not configured");
        try {
            byte[] nonce = new byte[12]; random.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
            cipher.updateAAD(aad);
            byte[] body = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            byte[] result = new byte[nonce.length + body.length];
            System.arraycopy(nonce, 0, result, 0, nonce.length);
            System.arraycopy(body, 0, result, nonce.length, body.length);
            return result;
        } catch (Exception exception) { throw new IllegalStateException("could not encrypt MFA secret"); }
    }
    public String decrypt(byte[] encoded, byte[] aad) {
        if (key == null) throw new IllegalStateException("dashboard MFA key is not configured");
        try {
            if (encoded == null || encoded.length < 29) throw new IllegalArgumentException("invalid MFA ciphertext");
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, java.util.Arrays.copyOfRange(encoded, 0, 12)));
            cipher.updateAAD(aad);
            return new String(cipher.doFinal(encoded, 12, encoded.length - 12), StandardCharsets.UTF_8);
        } catch (Exception exception) { throw new IllegalStateException("could not decrypt MFA secret"); }
    }
}
