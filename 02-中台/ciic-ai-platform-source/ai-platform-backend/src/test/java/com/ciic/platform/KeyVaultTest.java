package com.ciic.platform;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class KeyVaultTest {
 private final KeyVault vault=new KeyVault("11".repeat(32),"22".repeat(32));
 @Test void contextBindingRejectsSecretReplay(){String encrypted=vault.encrypt("secret","app-1");assertEquals("secret",vault.decrypt(encrypted,"app-1"));assertThrows(IllegalStateException.class,()->vault.decrypt(encrypted,"app-2"));}
 @Test void tamperingCannotReleaseSecret(){String encrypted=vault.encrypt("secret","app-1");assertThrows(IllegalStateException.class,()->vault.decrypt(encrypted.substring(0,encrypted.length()-4)+"AAAA","app-1"));}
 @Test void distinctKeysHaveDistinctFingerprintsAndNoPlaintextCiphertext(){assertNotEquals(vault.fingerprint("Abc"),vault.fingerprint("abc"));assertFalse(vault.encrypt("private-key","x").contains("private-key"));assertNotEquals(vault.generate(),vault.generate());}
}
