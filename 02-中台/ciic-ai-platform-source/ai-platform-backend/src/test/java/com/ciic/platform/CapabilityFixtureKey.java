package com.ciic.platform;
import java.nio.file.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;
/** Activates one synthetic fixture key only in a disposable schema; emits no secret. */
public class CapabilityFixtureKey {
 public static void main(String[] args)throws Exception{String schema=System.getenv("DB_NAME");if(schema==null||!schema.matches("ai_platform_oss_review_[a-f0-9]+"))throw new IllegalArgumentException("Disposable schema required");var data=JsonMapper.builder().build().readValue(Files.readString(Path.of(args[0])),Map.class);var vault=new KeyVault(System.getenv("VAULT_KEY"),System.getenv("FINGERPRINT_KEY"));var ds=new DriverManagerDataSource("jdbc:mysql://127.0.0.1:13307/"+schema,System.getenv("DB_USER"),System.getenv("DB_PASSWORD"));String id=(String)data.get("credentialId"),key=(String)data.get("key");new JdbcTemplate(ds).update("UPDATE credential SET encrypted_value=?,fingerprint=? WHERE id=?",vault.encrypt(key,id),vault.fingerprint(key),id);}
}
