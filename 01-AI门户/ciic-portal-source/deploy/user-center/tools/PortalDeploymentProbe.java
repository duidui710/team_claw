import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;

/** Read-only reconciliation of the isolated portal; never emits business identifiers. */
class PortalDeploymentProbe {
    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Expected isolated portal directory");
        Path root = Path.of(args[0]).toRealPath();
        if (!root.getParent().toString().endsWith("/.runtime/user-center") ||
                !(root.getFileName().toString().equals("portal") || root.getFileName().toString().matches("portal-(recovery|preflight)-[a-f0-9]{10}")))
            throw new IllegalArgumentException("Only the isolated portal is permitted");
        String url = "jdbc:h2:file:" + root.resolve("database/portal")
            + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;AUTO_SERVER=TRUE;IFEXISTS=TRUE";
        try (var connection = DriverManager.getConnection(url,
                System.getenv().getOrDefault("INVENTORY_DB_USERNAME", "sa"),
                System.getenv().getOrDefault("INVENTORY_DB_PASSWORD", ""))) {
            connection.setReadOnly(true); connection.setAutoCommit(false);
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            var digest = MessageDigest.getInstance("SHA-256");
            var queries = new LinkedHashMap<String,String>();
            queries.put("users", "SELECT id,username,nickname,role,enabled,deleted FROM mate_user ORDER BY id");
            queries.put("workspaces", "SELECT id,slug,owner_id,deleted FROM mate_workspace ORDER BY id");
            queries.put("memberships", "SELECT id,workspace_id,user_id,role,deleted FROM mate_workspace_member ORDER BY id");
            queries.put("mappings", "SELECT center_user_id,user_id,admitted,initialized FROM mate_center_identity ORDER BY center_user_id");
            var counts = new ArrayList<String>();
            for (var query : queries.entrySet()) {
                digest.update(query.getKey().getBytes(StandardCharsets.UTF_8));
                int count = 0;
                try (var statement = connection.prepareStatement(query.getValue()); var rows = statement.executeQuery()) {
                    while (rows.next()) {
                        count++;
                        for (int i=1; i<=rows.getMetaData().getColumnCount(); i++) {
                            String value = rows.getString(i);
                            byte[] bytes = value == null ? new byte[0] : value.getBytes(StandardCharsets.UTF_8);
                            digest.update((value == null ? "null:" : bytes.length + ":").getBytes(StandardCharsets.UTF_8));
                            digest.update(bytes);
                        }
                    }
                }
                counts.add("\"" + query.getKey() + "\":" + count);
            }
            String version;
            try (var statement=connection.prepareStatement("SELECT version FROM flyway_schema_history WHERE success=true AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1");var rows=statement.executeQuery()) {
                if (!rows.next()) throw new IllegalStateException("No migration history");
                version=rows.getString(1);
                if (!version.matches("[0-9]+")) throw new IllegalStateException("Unexpected schema version");
            }
            boolean consumed=false; int projections=0;
            if (Integer.parseInt(version)>=178) {
                try(var statement=connection.prepareStatement("SELECT cursor,last_success,last_error FROM mate_center_sync_state WHERE id=1");var rows=statement.executeQuery()) {
                    if (rows.next()) consumed=rows.getString(1)!=null && rows.getTimestamp(2)!=null && rows.getString(3)==null;
                }
                try(var statement=connection.prepareStatement("SELECT count(*) FROM mate_center_directory");var rows=statement.executeQuery()) {
                    rows.next();projections=rows.getInt(1);
                }
            }
            connection.rollback();
            System.out.println("{\"schemaVersion\":"+version+",\"businessDigest\":\""
                +HexFormat.of().formatHex(digest.digest())+"\",\"counts\":{"+String.join(",",counts)
                +"},\"directoryConsumed\":"+consumed+",\"directoryProjectionCount\":"+projections+"}");
        }
    }
}
