import java.nio.file.Path;
import java.sql.*;
import java.util.*;

/** Business identity inventory only. No credentials, external subjects or writes. */
class PortalMappingInventory {
    public static void main(String[] args) throws Exception {
        if(args.length!=1)throw new IllegalArgumentException("Expected isolated portal root");
        Path root=Path.of(args[0]).toRealPath();
        if(!root.getParent().toString().endsWith("/.runtime/user-center") ||
                !(root.getFileName().toString().equals("portal") || root.getFileName().toString().matches("portal-(recovery|preflight)-[a-f0-9]{10}")))
            throw new IllegalArgumentException("Only a private portal copy is permitted");
        String url="jdbc:h2:file:"+root.resolve("database/portal")+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;AUTO_SERVER=TRUE;IFEXISTS=TRUE";
        try(var connection=DriverManager.getConnection(url,System.getenv().getOrDefault("INVENTORY_DB_USERNAME","sa"),System.getenv().getOrDefault("INVENTORY_DB_PASSWORD",""))){
            connection.setReadOnly(true);connection.setAutoCommit(false);connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            var queries=new LinkedHashMap<String,String>();
            queries.put("users","SELECT id,username,nickname,role,enabled,deleted FROM mate_user ORDER BY id");
            queries.put("workspaces","SELECT id,slug,owner_id,deleted FROM mate_workspace ORDER BY id");
            queries.put("memberships","SELECT id,workspace_id,user_id,role,deleted FROM mate_workspace_member ORDER BY id");
            queries.put("mappings","SELECT center_user_id,user_id,admitted,initialized FROM mate_center_identity ORDER BY center_user_id");
            var sections=new ArrayList<String>();
            for(var query:queries.entrySet()){
                var objects=new ArrayList<String>();
                try(var statement=connection.prepareStatement(query.getValue());var rows=statement.executeQuery()){
                    var metadata=rows.getMetaData();
                    while(rows.next()){
                        var fields=new ArrayList<String>();
                        for(int i=1;i<=metadata.getColumnCount();i++){
                            Object value=rows.getObject(i);String encoded=value==null?"null":value instanceof Boolean?value.toString():quote(rows.getString(i));
                            fields.add(quote(metadata.getColumnLabel(i).toLowerCase(Locale.ROOT))+":"+encoded);
                        }
                        objects.add("{"+String.join(",",fields)+"}");
                    }
                }
                sections.add(quote(query.getKey())+":["+String.join(",",objects)+"]");
            }
            connection.rollback();System.out.println("{"+String.join(",",sections)+"}");
        }
    }
    static String quote(String value){
        StringBuilder result=new StringBuilder("\"");
        for(char c:value.toCharArray())switch(c){case '\\'->result.append("\\\\");case '"'->result.append("\\\"");case '\n'->result.append("\\n");case '\r'->result.append("\\r");case '\t'->result.append("\\t");default->{if(c<32)result.append(String.format("\\u%04x",(int)c));else result.append(c);}}
        return result.append('"').toString();
    }
}
