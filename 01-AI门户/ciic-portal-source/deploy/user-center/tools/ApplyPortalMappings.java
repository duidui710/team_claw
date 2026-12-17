import java.nio.file.*;
import java.sql.*;
import java.util.*;

/** One-time migration writes only the portal's own copy; never used in application runtime. */
class ApplyPortalMappings {
    public static void main(String[] args) throws Exception {
        if(args.length!=2)throw new IllegalArgumentException("Expected isolated portal root and mapping file");
        Path root=Path.of(args[0]).toRealPath();if(!root.toString().endsWith("/.runtime/user-center/portal"))throw new IllegalArgumentException("Only the test copy may be migrated");
        String url="jdbc:h2:file:"+root.resolve("database/portal")+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;AUTO_SERVER=TRUE;IFEXISTS=TRUE";
        try(var connection=DriverManager.getConnection(url,System.getenv().getOrDefault("INVENTORY_DB_USERNAME","sa"),System.getenv().getOrDefault("INVENTORY_DB_PASSWORD",""))){
            connection.setAutoCommit(false);
            try {
                for(String line:Files.readAllLines(Path.of(args[1]))){
                    String[] values=line.split("\\t",-1);if(values.length!=3)throw new IllegalArgumentException("Invalid mapping input");
                    String center=UUID.fromString(values[0]).toString();long local=Long.parseLong(values[1]);boolean admitted=Boolean.parseBoolean(values[2]);
                    try(var user=connection.prepareStatement("SELECT enabled,deleted FROM mate_user WHERE id=? FOR UPDATE")){
                        user.setLong(1,local);try(var rows=user.executeQuery()){
                            if(!rows.next() || rows.getInt("deleted")!=0 || (admitted && !rows.getBoolean("enabled")))throw new IllegalStateException("Legacy user status changed; review before migration");
                        }
                    }
                    try(var membership=connection.prepareStatement("SELECT count(*) FROM mate_workspace_member WHERE user_id=? AND deleted=0")){
                        membership.setLong(1,local);try(var rows=membership.executeQuery()){rows.next();if(rows.getInt(1)==0)throw new IllegalStateException("Legacy user has no workspace membership; repair explicitly before migration");}
                    }
                    boolean exists=false;
                    try(var check=connection.prepareStatement("SELECT center_user_id,user_id,admitted FROM mate_center_identity WHERE center_user_id=? OR user_id=? FOR UPDATE")){
                        check.setString(1,center);check.setLong(2,local);try(var rows=check.executeQuery()){
                            while(rows.next()){
                                if(!center.equals(rows.getString(1)) || rows.getLong(2)!=local || rows.getBoolean(3)!=admitted)throw new IllegalStateException("Conflicting portal mapping; no automatic remap");exists=true;
                            }
                        }
                    }
                    if(!exists)try(var insert=connection.prepareStatement("INSERT INTO mate_center_identity(center_user_id,user_id,admitted,initialized) VALUES (?,?,?,true)")){
                        insert.setString(1,center);insert.setLong(2,local);insert.setBoolean(3,admitted);insert.executeUpdate();
                    }
                }connection.commit();
            }catch(Exception e){connection.rollback();throw e;}
        }
        System.out.println("Portal mapping transaction committed; existing user/workspace/role rows unchanged.");
    }
}
