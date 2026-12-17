package vip.mate.auth.center;

import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="mateclaw.identity.mode",havingValue="user-center")
public class PortalCipher {
    private final SecretKeySpec key;
    private final SecureRandom random=new SecureRandom();
    public PortalCipher(PortalIdentityProperties properties) {
        byte[] raw=Base64.getDecoder().decode(properties.encryptionKey());
        if (raw.length!=32) throw new IllegalArgumentException("PORTAL_IDENTITY_ENCRYPTION_KEY must contain 32 random bytes");
        key=new SecretKeySpec(raw,"AES");java.util.Arrays.fill(raw,(byte)0);
    }
    public byte[] encrypt(byte[] plain,String purpose) {
        try {
            byte[] nonce=new byte[12];random.nextBytes(nonce);
            var cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,key,new GCMParameterSpec(128,nonce));
            cipher.updateAAD(purpose.getBytes(StandardCharsets.UTF_8));
            byte[] encrypted=cipher.doFinal(plain),result=new byte[13+encrypted.length];
            result[0]=1;System.arraycopy(nonce,0,result,1,12);System.arraycopy(encrypted,0,result,13,encrypted.length);
            return result;
        } catch (GeneralSecurityException e) { throw new IllegalStateException("Portal credential encryption failed",e); }
    }
    public byte[] decrypt(byte[] encrypted,String purpose) {
        if (encrypted.length<29 || encrypted[0]!=1) throw new IllegalStateException("Invalid encrypted portal credential");
        try {
            var cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,encrypted,1,12));
            cipher.updateAAD(purpose.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(encrypted,13,encrypted.length-13);
        } catch (GeneralSecurityException e) { throw new IllegalStateException("Portal credential decryption failed",e); }
    }
    public String encrypt(String plain,String purpose) {
        return Base64.getEncoder().encodeToString(encrypt(plain.getBytes(StandardCharsets.UTF_8),purpose));
    }
    public String decrypt(String encrypted,String purpose) {
        return new String(decrypt(Base64.getDecoder().decode(encrypted),purpose),StandardCharsets.UTF_8);
    }
}
