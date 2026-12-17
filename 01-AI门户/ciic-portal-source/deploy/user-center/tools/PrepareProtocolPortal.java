import java.nio.file.*;
import java.sql.*;
import java.util.UUID;

/** Deliberate fixture binding in a newly restored copy only; never a company identity migration. */
class PrepareProtocolPortal {
    public static void main(String[] args) throws Exception {
        if(args.length!=3)throw new IllegalArgumentException("Expected staging root, fixture UUID and explicit legacy user ID");
        Path root=Path.of(args[0]).toRealPath();
        if(!root.getParent().toString().endsWith("/.runtime/user-center") || !root.getFileName().toString().matches("portal-recovery-[a-f0-9]{10}"))
            throw new IllegalArgumentException("Only a private recovery copy is permitted");
        String center=UUID.fromString(args[1]).toString();long local=Long.parseLong(args[2]);
        String url="jdbc:h2:file:"+root.resolve("database/portal")+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;IFEXISTS=TRUE";
        try(var connection=DriverManager.getConnection(url,System.getenv().getOrDefault("INVENTORY_DB_USERNAME","sa"),System.getenv().getOrDefault("INVENTORY_DB_PASSWORD",""))){
            connection.setAutoCommit(false);
            try(var check=connection.prepareStatement("SELECT role FROM mate_user WHERE id=? AND enabled=true AND deleted=0")){
                check.setLong(1,local);try(var rows=check.executeQuery()){
                    if(!rows.next() || !"admin".equals(rows.getString(1)))throw new IllegalStateException("Expected the explicitly chosen legacy admin fixture");
                }
            }
            try(var statement=connection.createStatement()){statement.executeUpdate("DELETE FROM mate_center_identity");}
            try(var insert=connection.prepareStatement("INSERT INTO mate_center_identity(center_user_id,user_id,admitted,initialized) VALUES (?,?,true,true)")){
                insert.setString(1,center);insert.setLong(2,local);insert.executeUpdate();
            }
            connection.commit();
        }
        System.out.println("Fixture identity mapped in private staging copy.");
    }
}
