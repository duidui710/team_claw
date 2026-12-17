import java.nio.file.*;
import java.sql.*;
import java.util.UUID;

/** Role fixture for real rendering checks, restricted to the newly recovered test copy. */
class ProtocolRenderRole {
    public static void main(String[] args) throws Exception {
        if(args.length!=3)throw new IllegalArgumentException("Expected private recovery root, fixture UUID and role mode");
        Path root=Path.of(args[0]).toRealPath();
        if(!root.getParent().toString().endsWith("/.runtime/user-center") || !root.getFileName().toString().matches("portal-recovery-[a-f0-9]{10}"))
            throw new IllegalArgumentException("Only a private recovery copy is permitted");
        String center=UUID.fromString(args[1]).toString();String mode=args[2];
        if(!java.util.Set.of("user","admin","count").contains(mode))throw new IllegalArgumentException("Unknown render fixture mode");
        String url="jdbc:h2:file:"+root.resolve("database/portal")+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;AUTO_SERVER=TRUE;IFEXISTS=TRUE";
        try(var connection=DriverManager.getConnection(url,System.getenv().getOrDefault("INVENTORY_DB_USERNAME","sa"),System.getenv().getOrDefault("INVENTORY_DB_PASSWORD",""))){
            connection.setAutoCommit(false);
            try(var check=connection.prepareStatement("SELECT u.role FROM mate_user u JOIN mate_center_identity i ON i.user_id=u.id WHERE u.id=1 AND u.enabled=true AND u.deleted=0 AND i.center_user_id=? AND i.admitted=true AND i.initialized=true")){
                check.setString(1,center);try(var rows=check.executeQuery()){
                    if(!rows.next())throw new IllegalStateException("Expected the explicitly mapped protocol fixture");
                    String current=rows.getString(1);
                    if(!mode.equals("count")){
                        String expected=mode.equals("user")?"admin":"user";
                        if(!expected.equals(current))throw new IllegalStateException("Unexpected fixture role transition");
                        try(var update=connection.prepareStatement("UPDATE mate_user SET role=? WHERE id=1 AND role=?")){
                            update.setString(1,mode);update.setString(2,expected);
                            if(update.executeUpdate()!=1)throw new IllegalStateException("Fixture role changed concurrently");
                        }
                    }
                }
            }
            long sessions;
            try(var statement=connection.createStatement();var rows=statement.executeQuery("SELECT count(*) FROM portal_session WHERE principal_name=(SELECT username FROM mate_user WHERE id=1)")){rows.next();sessions=rows.getLong(1);}
            connection.commit();System.out.println("{\"sessions\":"+sessions+"}");
        }
    }
}
