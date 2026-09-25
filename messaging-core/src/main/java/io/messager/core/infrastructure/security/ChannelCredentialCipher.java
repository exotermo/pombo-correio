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
public class ChannelCredentialCipher {
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();
    public ChannelCredentialCipher(@Value("${messaging.channel-credentials.key:}") String encodedKey) {
        if (encodedKey.isBlank()) { key=null; return; } // WhatsApp-only deployments need no credential key.
        byte[] raw=Base64.getDecoder().decode(encodedKey);
        if(raw.length!=32) throw new IllegalArgumentException("channel credential key must be 32 random bytes encoded as Base64");
        key=new SecretKeySpec(raw,"AES");
    }
    public boolean configured() { return key!=null; }
    public byte[] encrypt(String plaintext) {
        if(key==null) throw new IllegalStateException("channel credential encryption key is not configured");
        try {
            byte[] nonce=new byte[12]; random.nextBytes(nonce);
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE,key,new GCMParameterSpec(128,nonce));
            byte[] body=cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] result=new byte[nonce.length+body.length]; System.arraycopy(nonce,0,result,0,nonce.length); System.arraycopy(body,0,result,nonce.length,body.length); return result;
        } catch (Exception e) { throw new IllegalStateException("could not encrypt channel credentials",e); }
    }
    public String decrypt(byte[] encrypted) {
        if(key==null) throw new IllegalStateException("channel credential encryption key is not configured");
        try {
            byte[] nonce=java.util.Arrays.copyOfRange(encrypted,0,12);
            byte[] body=java.util.Arrays.copyOfRange(encrypted,12,encrypted.length);
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,nonce));
            return new String(cipher.doFinal(body),StandardCharsets.UTF_8);
        } catch (Exception e) { throw new IllegalStateException("could not decrypt channel credentials",e); }
    }
}
