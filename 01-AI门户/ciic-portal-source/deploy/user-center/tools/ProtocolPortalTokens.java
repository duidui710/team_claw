import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Acceptance-only token metadata inspection/expiry in the named recovery copy. Never prints tokens. */
class ProtocolPortalTokens {
    static final ObjectMapper JSON=new ObjectMapper();
    public static void main(String[] args) throws Exception {
        if(args.length!=3 || !Set.of("inspect","expire-access").contains(args[1]))throw new IllegalArgumentException("Invalid protocol token operation");
        Path root=Path.of(args[0]).toRealPath();String center=UUID.fromString(args[2]).toString();
        if(!root.getParent().toString().endsWith("/.runtime/user-center") || !root.getFileName().toString().matches("portal-recovery-[a-f0-9]{10}"))throw new IllegalArgumentException("Only a private recovery copy is permitted");
        byte[] key=Base64.getDecoder().decode(System.getenv("PROTOCOL_PORTAL_ENCRYPTION_KEY"));if(key.length!=32)throw new IllegalArgumentException("Protocol encryption key missing");
        String url="jdbc:h2:file:"+root.resolve("database/portal")+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;AUTO_SERVER=TRUE;IFEXISTS=TRUE";
        try(var connection=DriverManager.getConnection(url,System.getenv().getOrDefault("INVENTORY_DB_USERNAME","sa"),System.getenv().getOrDefault("INVENTORY_DB_PASSWORD",""))){
            connection.setAutoCommit(false);
            try(var query=connection.prepareStatement("SELECT registration_id,principal_name,encrypted_tokens FROM mate_center_authorized_client WHERE center_user_id=? FOR UPDATE")){
                query.setString(1,center);try(var rows=query.executeQuery()){
                    if(!rows.next())throw new IllegalStateException("Expected one authorized-client fixture");
                    String registration=rows.getString(1),principal=rows.getString(2),encrypted=rows.getString(3);if(rows.next())throw new IllegalStateException("Ambiguous authorized-client fixture");
                    String purpose="portal-client:"+registration+":"+principal;
                    byte[] raw=Base64.getDecoder().decode(encrypted);if(raw.length<29 || raw[0]!=1)throw new IllegalStateException("Unknown credential format");
                    var cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,raw,1,12));cipher.updateAAD(purpose.getBytes(StandardCharsets.UTF_8));
                    var data=(ObjectNode)JSON.readTree(cipher.doFinal(raw,13,raw.length-13));
                    if(!center.equals(data.path("centerId").asText()))throw new IllegalStateException("Wrong token fixture identity");
                    if(args[1].equals("expire-access")){
                        data.put("issued",Instant.now().minusSeconds(120).toString());data.put("expires",Instant.now().minusSeconds(5).toString());
                        byte[] nonce=new byte[12];new SecureRandom().nextBytes(nonce);cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,nonce));cipher.updateAAD(purpose.getBytes(StandardCharsets.UTF_8));
                        byte[] sealed=cipher.doFinal(JSON.writeValueAsBytes(data)),envelope=new byte[13+sealed.length];envelope[0]=1;System.arraycopy(nonce,0,envelope,1,12);System.arraycopy(sealed,0,envelope,13,sealed.length);
                        try(var update=connection.prepareStatement("UPDATE mate_center_authorized_client SET encrypted_tokens=? WHERE registration_id=? AND principal_name=?")){
                            update.setString(1,Base64.getEncoder().encodeToString(envelope));update.setString(2,registration);update.setString(3,principal);if(update.executeUpdate()!=1)throw new IllegalStateException("Fixture changed concurrently");
                        }
                    }
                    connection.commit();
                    System.out.println(JSON.writeValueAsString(Map.of("accessSha256",digest(data.path("access").asText()),"refreshSha256",digest(data.path("refresh").asText()),"expiresAt",data.path("expires").asText())));
                }
            }
        }finally{Arrays.fill(key,(byte)0);}
    }
    static String digest(String value) throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
}
