import java.nio.file.*;
import java.sql.*;

/** Run only against the private, offline copy. Preserves user IDs, workspace IDs and roles. */
class IsolatePortalCopy {
    public static void main(String[] args) throws Exception {
        if(args.length!=1)throw new IllegalArgumentException("Expected the private portal directory");
        var root=Path.of(args[0]).toRealPath();
        if(!root.getParent().toString().endsWith("/.runtime/user-center") ||
                !(root.getFileName().toString().equals("portal") || root.getFileName().toString().matches("portal-(preflight|recovery)-[a-f0-9]{10}")))
            throw new IllegalArgumentException("Only a named private development copy may be prepared");
        var db=root.resolve("database/portal");
        try(var connection=DriverManager.getConnection("jdbc:h2:file:"+db+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;IFEXISTS=TRUE",System.getenv().getOrDefault("INVENTORY_DB_USERNAME","sa"),System.getenv().getOrDefault("INVENTORY_DB_PASSWORD",""))){
            connection.setAutoCommit(false);
            try(var statement=connection.createStatement()){
                statement.executeUpdate("UPDATE mate_channel SET enabled=false");
                statement.executeUpdate("UPDATE mate_cron_job SET enabled=false");
                statement.executeUpdate("UPDATE mate_model_provider SET enabled=false,api_key=''");
            }
            try(var statement=connection.prepareStatement("SELECT id FROM mate_workspace ORDER BY id");var rows=statement.executeQuery();var update=connection.prepareStatement("UPDATE mate_workspace SET base_path=? WHERE id=?")){
                while(rows.next()){
                    var workspace=root.resolve("workspaces/"+rows.getString(1));Files.createDirectories(workspace);
                    update.setString(1,workspace.toString());update.setLong(2,rows.getLong(1));update.executeUpdate();
                }
            }
            connection.commit();
        }
        try(var connection=DriverManager.getConnection("jdbc:h2:file:"+db+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;IFEXISTS=TRUE",System.getenv().getOrDefault("INVENTORY_DB_USERNAME","sa"),System.getenv().getOrDefault("INVENTORY_DB_PASSWORD",""));var statement=connection.createStatement()){
            for(String sql:new String[]{"SELECT count(*) FROM mate_channel WHERE enabled=true",
                    "SELECT count(*) FROM mate_cron_job WHERE enabled=true",
                    "SELECT count(*) FROM mate_model_provider WHERE enabled=true OR (api_key IS NOT NULL AND api_key <> '')"}) {
                try(var rows=statement.executeQuery(sql)){rows.next();if(rows.getLong(1)!=0)throw new IllegalStateException("Test copy isolation did not apply");}
            }
            try(var rows=statement.executeQuery("SELECT base_path FROM mate_workspace")) {
                while(rows.next())if(!Path.of(rows.getString(1)).normalize().startsWith(root.resolve("workspaces")))
                    throw new IllegalStateException("Workspace path escaped the isolated copy");
            }
        }
        System.out.println("Test copy isolation verified: channel/cron/provider execution disabled; workspace paths relocated.");
    }
}
