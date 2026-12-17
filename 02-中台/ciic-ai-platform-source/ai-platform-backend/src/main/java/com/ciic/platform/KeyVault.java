package com.ciic.platform;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
@Component
public final class KeyVault {
 private final byte[] encryptionKey,fingerprintKey; private final SecureRandom random=new SecureRandom();
 public KeyVault(@Value("${platform.vault-key}") String vault,@Value("${platform.fingerprint-key}") String fingerprint){
  encryptionKey=HexFormat.of().parseHex(vault);fingerprintKey=HexFormat.of().parseHex(fingerprint);
  if(encryptionKey.length!=32||fingerprintKey.length!=32)throw new IllegalArgumentException("Secret keys must contain 32 bytes");
 }
 public String generate(){byte[] b=new byte[32];random.nextBytes(b);return "sk-"+Base64.getUrlEncoder().withoutPadding().encodeToString(b);}
 public String fingerprint(String raw){try{Mac m=Mac.getInstance("HmacSHA256");m.init(new SecretKeySpec(fingerprintKey,"HmacSHA256"));return HexFormat.of().formatHex(m.doFinal(raw.getBytes(StandardCharsets.UTF_8)));}catch(GeneralSecurityException e){throw new IllegalStateException("Fingerprint unavailable",e);}}
 public String encrypt(String text,String context){try{byte[] iv=new byte[12];random.nextBytes(iv);Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(encryptionKey,"AES"),new GCMParameterSpec(128,iv));c.updateAAD(context.getBytes(StandardCharsets.UTF_8));byte[] data=c.doFinal(text.getBytes(StandardCharsets.UTF_8));return Base64.getEncoder().encodeToString(iv)+"."+Base64.getEncoder().encodeToString(data);}catch(GeneralSecurityException e){throw new IllegalStateException("Encryption unavailable",e);}}
 public String decrypt(String value,String context){try{String[] p=value.split("\\.",2);Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.DECRYPT_MODE,new SecretKeySpec(encryptionKey,"AES"),new GCMParameterSpec(128,Base64.getDecoder().decode(p[0])));c.updateAAD(context.getBytes(StandardCharsets.UTF_8));return new String(c.doFinal(Base64.getDecoder().decode(p[1])),StandardCharsets.UTF_8);}catch(GeneralSecurityException|IllegalArgumentException e){throw new IllegalStateException("Secret integrity check failed");}}
 public static String id(String kind){return kind+"-"+UUID.randomUUID().toString().replace("-","");}
}
