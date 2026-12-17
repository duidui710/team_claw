import java.nio.file.*;
import java.sql.*;
import java.util.Locale;

/** H2's supported online backup, never a byte-copy of a running .mv.db file. */
class PortalSnapshot {
    public static void main(String[] args) throws Exception {
        if(args.length!=1)throw new IllegalArgumentException("Private backup destination required");
        String url=System.getenv("INVENTORY_DB_URL");
        if(url==null || !url.startsWith("jdbc:h2:file:") || !url.toUpperCase(Locale.ROOT).contains("IFEXISTS=TRUE"))throw new IllegalArgumentException("Existing H2 URL required");
        Path target=Path.of(args[0]).toAbsolutePath();if(Files.exists(target))throw new IllegalArgumentException("Backup target already exists");
        try(var connection=DriverManager.getConnection(url,System.getenv().getOrDefault("INVENTORY_DB_USERNAME","sa"),System.getenv().getOrDefault("INVENTORY_DB_PASSWORD",""));var statement=connection.createStatement()){
            statement.execute("BACKUP TO '"+target.toString().replace("'","''")+"'");
        }
        System.out.println("Consistent online snapshot created.");
    }
}
