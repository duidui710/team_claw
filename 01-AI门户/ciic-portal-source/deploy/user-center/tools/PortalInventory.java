import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.*;
import java.util.*;

/** Standalone read-only JDBC inventory, with no Spring startup or business migrations. */
class PortalInventory {
    public static void main(String[] args) throws Exception {
        if(args.length!=1)throw new IllegalArgumentException("Expected a private output path");
        String url=System.getenv("INVENTORY_DB_URL");
        if(url==null || !url.startsWith("jdbc:h2:file:") || !url.toUpperCase(Locale.ROOT).contains("IFEXISTS=TRUE"))throw new IllegalArgumentException("Existing H2 file URL required");
        var output=Path.of(args[0]);
        if(Files.exists(output))throw new IllegalArgumentException("Choose a new inventory output path");
        try(var connection=DriverManager.getConnection(url,System.getenv().getOrDefault("INVENTORY_DB_USERNAME","sa"),System.getenv().getOrDefault("INVENTORY_DB_PASSWORD",""))){
            connection.setReadOnly(true);connection.setAutoCommit(false);connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            Map<String,String> queries=new LinkedHashMap<>();
            queries.put("users","SELECT id,username,nickname,role,enabled,deleted FROM mate_user ORDER BY id");
            queries.put("externalBindings","SELECT id,user_id,provider,external_id,union_id,deleted FROM mate_user_external_identity ORDER BY id");
            queries.put("workspaces","SELECT id,slug,owner_id,deleted FROM mate_workspace ORDER BY id");
            queries.put("memberships","SELECT id,workspace_id,user_id,role,deleted FROM mate_workspace_member ORDER BY id");
            List<String> sections=new ArrayList<>();
            for(var query:queries.entrySet()){
                try(var statement=connection.prepareStatement(query.getValue());var rows=statement.executeQuery()){
                    var metadata=rows.getMetaData();List<String> objects=new ArrayList<>();
                    while(rows.next()){
                        List<String> fields=new ArrayList<>();
                        for(int i=1;i<=metadata.getColumnCount();i++){
                            Object value=rows.getObject(i);String encoded=value==null?"null":value instanceof Boolean?value.toString():quote(rows.getString(i));
                            fields.add(quote(metadata.getColumnLabel(i).toLowerCase(Locale.ROOT))+":"+encoded);
                        }objects.add("{"+String.join(",",fields)+"}");
                    }sections.add(quote(query.getKey())+":"+"["+String.join(",",objects)+"]");
                }
            }
            connection.rollback();
            Files.createFile(output,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            Files.writeString(output,"{"+String.join(",",sections)+"}\n");
        }
        System.out.println("Read-only portal inventory saved to private output; no business data changed.");
    }
    static String quote(String text){
        StringBuilder out=new StringBuilder("\"");
        for(char c:text.toCharArray())switch(c){case '\\'->out.append("\\\\");case '"'->out.append("\\\"");case '\n'->out.append("\\n");case '\r'->out.append("\\r");case '\t'->out.append("\\t");default->{if(c<32)out.append(String.format("\\u%04x",(int)c));else out.append(c);}}
        return out.append('"').toString();
    }
}
