import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Logical business-table reconciliation. Never exports row values or credentials. */
class PortalBusinessSnapshot {
    static final ObjectMapper JSON=new ObjectMapper();
    static final Set<String> DISCARDABLE=Set.of("flyway_schema_history","shedlock","portal_session","portal_session_attributes",
        "mate_personal_access_token","mate_center_authorized_client","mate_center_ticket",
        "mate_center_sync_state","mate_center_directory","mate_center_consumed_event");
    public static void main(String[] args) throws Exception {
        if(args.length!=1)throw new IllegalArgumentException("Expected a private portal directory");
        Path root=Path.of(args[0]).toRealPath();String name=root.getFileName().toString();
        if(!root.getParent().toString().endsWith("/.runtime/user-center") ||
                !(name.equals("portal") || name.matches("portal-recovery-[a-f0-9]{10}")))
            throw new IllegalArgumentException("Only private portal recovery copies are permitted");
        String url="jdbc:h2:file:"+root.resolve("database/portal")+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;AUTO_SERVER=TRUE;IFEXISTS=TRUE";
        try(var connection=DriverManager.getConnection(url,System.getenv().getOrDefault("INVENTORY_DB_USERNAME","sa"),System.getenv().getOrDefault("INVENTORY_DB_PASSWORD",""))){
            connection.setReadOnly(true);connection.setAutoCommit(false);connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            var tables=new ArrayList<String>();
            try(var statement=connection.prepareStatement("SELECT table_name FROM information_schema.tables WHERE table_schema='public' AND table_type='BASE TABLE' ORDER BY table_name");var rows=statement.executeQuery()){
                while(rows.next())if(!DISCARDABLE.contains(rows.getString(1)))tables.add(rows.getString(1));
            }
            var summary=new ArrayList<String>();var total=MessageDigest.getInstance("SHA-256");
            for(String table:tables){
                if(!table.matches("[a-z0-9_]+"))throw new IllegalStateException("Unexpected table identifier requires review");
                var hashes=new ArrayList<String>();
                try(var statement=connection.prepareStatement("SELECT * FROM \""+table+"\"");var rows=statement.executeQuery()){
                    var metadata=rows.getMetaData();
                    while(rows.next()){
                        var digest=MessageDigest.getInstance("SHA-256");
                        for(int col=1;col<=metadata.getColumnCount();col++){
                            add(digest,metadata.getColumnName(col));add(digest,metadata.getColumnTypeName(col));
                            int type=metadata.getColumnType(col);
                            if(type==Types.BLOB || type==Types.BINARY || type==Types.VARBINARY || type==Types.LONGVARBINARY){
                                byte[] value=rows.getBytes(col);add(digest,value==null?null:HexFormat.of().formatHex(value));
                            }else{
                                String value=rows.getString(col);
                                if(value!=null && metadata.getColumnName(col).endsWith("_json")){
                                    try{JsonNode parsed=JSON.readTree(value);if(parsed!=null)value=JSON.writeValueAsString(canonical(parsed));}
                                    catch(com.fasterxml.jackson.core.JsonProcessingException ignored){/* Keep malformed legacy values byte-sensitive. */}
                                }
                                if(table.equals("mate_workspace") && metadata.getColumnName(col).equals("base_path") && value!=null){
                                    Path path=Path.of(value).normalize();Path original=root.getParent().resolve("portal/workspaces");Path restored=root.resolve("workspaces");
                                    if(path.startsWith(restored))value="<PORTAL_WORKSPACES>/"+restored.relativize(path);
                                    else if(path.startsWith(original))value="<PORTAL_WORKSPACES>/"+original.relativize(path);
                                }
                                add(digest,value);
                            }
                        }
                        hashes.add(HexFormat.of().formatHex(digest.digest()));
                    }
                }
                Collections.sort(hashes);var digest=MessageDigest.getInstance("SHA-256");
                for(String hash:hashes)add(digest,hash);
                String sha=HexFormat.of().formatHex(digest.digest());add(total,table);add(total,sha);
                summary.add("\""+table+"\":{\"rows\":"+hashes.size()+",\"sha256\":\""+sha+"\"}");
            }
            connection.rollback();
            System.out.println("{\"format\":2,\"jsonObjectKeyOrderNormalized\":true,\"businessSha256\":\""+HexFormat.of().formatHex(total.digest())+"\",\"tables\":{"+String.join(",",summary)+"},\"excludedTables\":["
                +String.join(",",DISCARDABLE.stream().sorted().map(value->"\""+value+"\"").toList())+"]}");
        }
    }
    static JsonNode canonical(JsonNode value){
        if(value.isObject()){
            var result=JSON.createObjectNode();var names=new ArrayList<String>();value.fieldNames().forEachRemaining(names::add);Collections.sort(names);
            for(String name:names)result.set(name,canonical(value.get(name)));return result;
        }
        if(value.isArray()){var result=JSON.createArrayNode();for(JsonNode element:value)result.add(canonical(element));return result;}
        return value;
    }
    static void add(MessageDigest digest,String value){
        byte[] bytes=value==null?new byte[0]:value.getBytes(StandardCharsets.UTF_8);
        digest.update((value==null?"null:":bytes.length+":").getBytes(StandardCharsets.UTF_8));digest.update(bytes);
    }
}
