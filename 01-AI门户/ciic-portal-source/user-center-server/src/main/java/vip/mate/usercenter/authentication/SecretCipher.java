package vip.mate.usercenter.authentication;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;
import vip.mate.usercenter.configuration.CenterProperties;

/** Versioned AES-GCM envelopes. Context binds ciphertext to its storage purpose. */
@Component
public class SecretCipher {
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public SecretCipher(CenterProperties properties) {
        byte[] material;
        try { material = Base64.getDecoder().decode(properties.encryptionKey()); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("UC_ENCRYPTION_KEY must be base64"); }
        if (material.length != 32) throw new IllegalArgumentException("UC_ENCRYPTION_KEY must contain 32 random bytes");
        this.key = new SecretKeySpec(material, "AES");
        Arrays.fill(material, (byte) 0);
    }

    public String encrypt(String plain, String context) {
        return Base64.getEncoder().encodeToString(encrypt(plain.getBytes(StandardCharsets.UTF_8), context));
    }

    public String decrypt(String encoded, String context) {
        return new String(decrypt(Base64.getDecoder().decode(encoded), context), StandardCharsets.UTF_8);
    }

    public byte[] encrypt(byte[] plain, String context) {
        try {
            byte[] iv = new byte[12]; random.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            c.updateAAD(context.getBytes(StandardCharsets.UTF_8));
            byte[] result = c.doFinal(plain);
            byte[] envelope = new byte[13 + result.length];
            envelope[0] = 1;
            System.arraycopy(iv, 0, envelope, 1, 12);
            System.arraycopy(result, 0, envelope, 13, result.length);
            return envelope;
        } catch (GeneralSecurityException e) { throw new IllegalStateException("Secret encryption failed", e); }
    }

    public byte[] decrypt(byte[] encrypted, String context) {
        if (encrypted.length < 29 || encrypted[0] != 1) throw new IllegalStateException("Invalid encrypted envelope");
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, encrypted, 1, 12));
            c.updateAAD(context.getBytes(StandardCharsets.UTF_8));
            return c.doFinal(encrypted, 13, encrypted.length - 13);
        } catch (GeneralSecurityException e) { throw new IllegalStateException("Secret decryption failed", e); }
    }

    public static String hash(String value) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }
}
