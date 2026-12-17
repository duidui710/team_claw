import java.nio.file.Path;
import java.sql.*;

/** Recovery-only revocation. Never opens the live/original portal directory. */
class PrepareRecoveredPortal {
    public static void main(String[] args) throws Exception {
        if(args.length!=2 || !java.util.Set.of("clear-credentials","change-role-fixture","seed-credential-fixtures").contains(args[1]))throw new IllegalArgumentException("Invalid recovery operation");
        Path root=Path.of(args[0]).toRealPath();
        if(!root.getParent().toString().endsWith("/.runtime/user-center") || !root.getFileName().toString().matches("portal-recovery-[a-f0-9]{10}"))
            throw new IllegalArgumentException("Only a named recovery staging copy is permitted");
        String url="jdbc:h2:file:"+root.resolve("database/portal")+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;IFEXISTS=TRUE";
        try(var connection=DriverManager.getConnection(url,System.getenv().getOrDefault("INVENTORY_DB_USERNAME","sa"),System.getenv().getOrDefault("INVENTORY_DB_PASSWORD",""))){
            connection.setAutoCommit(false);
            if(args[1].equals("change-role-fixture")){
                try(var statement=connection.createStatement()){
                    if(statement.executeUpdate("UPDATE mate_user SET role=CASE WHEN role='admin' THEN 'user' ELSE 'admin' END WHERE id=(SELECT MIN(id) FROM mate_user)")!=1)
                        throw new IllegalStateException("Expected a recovery-only business fixture row");
                }
            }else if(args[1].equals("seed-credential-fixtures")){
                String token=System.getenv("RECOVERY_FIXTURE_PAT");
                if(token==null || !token.matches("mc_[A-Za-z0-9_-]{32,}"))throw new IllegalArgumentException("Private recovery token fixture missing");
                String hash=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(token.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                try(var statement=connection.prepareStatement("INSERT INTO mate_personal_access_token(id,user_id,name,token_hash,scopes,enabled,create_time,update_time,deleted,center_user_id,credential_epoch) SELECT ?,user_id,'Recovery staging fixture',?,'*',true,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,0,center_user_id,1 FROM mate_center_identity WHERE user_id IS NOT NULL ORDER BY center_user_id LIMIT 1")){
                    statement.setLong(1,8_000_000_000_000_000_000L+java.util.concurrent.ThreadLocalRandom.current().nextLong(100000000));statement.setString(2,hash);
                    if(statement.executeUpdate()!=1)throw new IllegalStateException("Recovery fixture needs an existing mapped business user");
                }
            }else{
                try(var statement=connection.createStatement()){
                    statement.executeUpdate("UPDATE mate_personal_access_token SET enabled=false");
                    statement.executeUpdate("DELETE FROM mate_center_authorized_client");
                    statement.executeUpdate("DELETE FROM portal_session");
                    statement.executeUpdate("DELETE FROM mate_center_ticket");
                    // Force a fresh policy-scoped baseline rather than trusting
                    // the backup's stale directory visibility/cursor.
                    statement.executeUpdate("DELETE FROM mate_center_directory");
                    statement.executeUpdate("DELETE FROM mate_center_consumed_event");
                    statement.executeUpdate("UPDATE mate_center_sync_state SET cursor=NULL,last_success=NULL,last_error=NULL WHERE id=1");
                    try(var rows=statement.executeQuery("SELECT (SELECT count(*) FROM mate_personal_access_token WHERE enabled=true)+(SELECT count(*) FROM mate_center_authorized_client)+(SELECT count(*) FROM portal_session)+(SELECT count(*) FROM mate_center_ticket)")){
                        rows.next();if(rows.getLong(1)!=0)throw new IllegalStateException("Restored credentials remain usable");
                    }
                }
            }
            connection.commit();
        }
        System.out.println("Recovery staging operation committed.");
    }
}
