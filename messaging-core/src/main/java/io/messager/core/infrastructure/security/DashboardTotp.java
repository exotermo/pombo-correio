package io.messager.core.infrastructure.security;

import java.nio.ByteBuffer;
import java.security.SecureRandom;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

@Component
public class DashboardTotp {
    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private final SecureRandom random = new SecureRandom();
    public String newSecret() {
        byte[] bytes = new byte[20]; random.nextBytes(bytes);
        StringBuilder result = new StringBuilder(32);
        int buffer = 0, bits = 0;
        for (byte value : bytes) {
            buffer = (buffer << 8) | (value & 0xff); bits += 8;
            while (bits >= 5) { result.append(ALPHABET.charAt((buffer >> (bits - 5)) & 31)); bits -= 5; }
        }
        if (bits > 0) result.append(ALPHABET.charAt((buffer << (5 - bits)) & 31));
        return result.toString();
    }
    public long matchingCounter(String secret, String code, long lastCounter, long nowSeconds) {
        if (code == null || !code.matches("[0-9]{6}")) return -1;
        long current = nowSeconds / 30;
        for (long counter = current - 1; counter <= current + 1; counter++) {
            if (counter > lastCounter && code.equals(code(secret, counter))) return counter;
        }
        return -1;
    }
    public String code(String secret, long counter) {
        try {
            byte[] key = decode(secret);
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] digest = mac.doFinal(ByteBuffer.allocate(8).putLong(counter).array());
            int offset = digest[digest.length - 1] & 0x0f;
            int value = ((digest[offset] & 0x7f) << 24) | ((digest[offset+1] & 0xff) << 16)
                | ((digest[offset+2] & 0xff) << 8) | (digest[offset+3] & 0xff);
            return "%06d".formatted(value % 1_000_000);
        } catch (Exception exception) { throw new IllegalStateException("TOTP calculation failed"); }
    }
    private static byte[] decode(String base32) {
        byte[] output = new byte[base32.length() * 5 / 8];
        int buffer = 0, bits = 0, index = 0;
        for (char character : base32.toUpperCase(java.util.Locale.ROOT).toCharArray()) {
            int value = ALPHABET.indexOf(character);
            if (value < 0) throw new IllegalArgumentException("invalid TOTP secret");
            buffer = (buffer << 5) | value; bits += 5;
            if (bits >= 8) { output[index++] = (byte)(buffer >> (bits - 8)); bits -= 8; }
        }
        return output;
    }
}
