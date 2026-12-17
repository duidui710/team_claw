import java.nio.file.*;
import java.sql.*;
import java.util.*;

/** Counts only in the named clean-install run; never opens an existing portal. */
class CleanPortalProbe {
    public static void main(String[] args) throws Exception {
        if(args.length!=2)throw new IllegalArgumentException("Expected clean-install portal root and fixture UUID");
        Path root=Path.of(args[0]).toRealPath();
        if(!root.getFileName().toString().equals("portal") || !root.getParent().getFileName().toString().matches("clean-install-[a-f0-9]{10}") || !root.getParent().getParent().toString().endsWith("/.runtime/user-center"))
            throw new IllegalArgumentException("Only a private clean installation is permitted");
        String subject=UUID.fromString(args[1]).toString();
        String url="jdbc:h2:file:"+root.resolve("database/portal")+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;AUTO_SERVER=TRUE;IFEXISTS=TRUE";
        try(var c=DriverManager.getConnection(url,"sa",System.getenv("INVENTORY_DB_PASSWORD"))){
            c.setReadOnly(true);c.setAutoCommit(false);c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            var fields=new ArrayList<String>();
            for(String table:List.of("mate_user","mate_workspace","mate_workspace_member","mate_center_identity","mate_center_authorized_client","mate_center_directory")){
                try(var s=c.createStatement();var rows=s.executeQuery("SELECT COUNT(*) FROM "+table)){rows.next();fields.add("\""+table+"\":"+rows.getLong(1));}
            }
            try(var s=c.createStatement();var rows=s.executeQuery("SELECT version FROM flyway_schema_history WHERE success=true AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1")){
                if(!rows.next() || !rows.getString(1).matches("[0-9]+"))throw new IllegalStateException("Missing migrations");fields.add("\"schemaVersion\":"+rows.getString(1));
            }
            try(var s=c.prepareStatement("SELECT count(*) FROM mate_center_directory WHERE kind='USER' AND id=?")){
                s.setString(1,subject);try(var rows=s.executeQuery()){rows.next();fields.add("\"expectedPersonPresent\":"+(rows.getLong(1)==1));}
            }
            try(var s=c.createStatement();var rows=s.executeQuery("SELECT cursor,last_success,last_error FROM mate_center_sync_state WHERE id=1")){
                boolean consumed=rows.next() && rows.getString(1)!=null && rows.getTimestamp(2)!=null && rows.getString(3)==null;
                fields.add("\"directoryConsumed\":"+consumed);
            }
            c.rollback();System.out.println("{"+String.join(",",fields)+"}");
        }
    }
}
