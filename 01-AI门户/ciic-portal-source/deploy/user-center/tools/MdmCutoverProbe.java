import java.nio.file.*;
import java.sql.*;
import java.util.*;

/** Read-only reconciliation for an isolated mdm-cutover acceptance database. */
class MdmCutoverProbe {
    public static void main(String[] args) throws Exception {
        if(args.length!=1)throw new IllegalArgumentException("Expected isolated run folder");
        Path run=Path.of(args[0]).toRealPath();
        if(!run.getFileName().toString().matches("mdm-cutover-[a-f0-9]{10}") || !run.getParent().toString().endsWith("/.runtime/user-center"))
            throw new IllegalArgumentException("Only an isolated MDM cutover run is permitted");
        String url="jdbc:h2:file:"+run.resolve("portal/database/portal")+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;AUTO_SERVER=TRUE;IFEXISTS=TRUE";
        try(var c=DriverManager.getConnection(url,"sa",System.getenv("INVENTORY_DB_PASSWORD"))){
            c.setReadOnly(true);c.setAutoCommit(false);c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            var values=new LinkedHashMap<String,Object>();
            count(c,values,"totalUsers","SELECT count(*) FROM mate_user");
            count(c,values,"totalWorkspaces","SELECT count(*) FROM mate_workspace");
            count(c,values,"totalMemberships","SELECT count(*) FROM mate_workspace_member WHERE deleted=0");
            boolean projectedColumns=hasColumn(c,"MATE_USER","ORG_CODE") && hasColumn(c,"MATE_WORKSPACE","ORG_CODE");
            if(projectedColumns){
                count(c,values,"legacyUsers","SELECT count(*) FROM mate_user WHERE org_code IS NULL");
                count(c,values,"legacyWorkspaces","SELECT count(*) FROM mate_workspace WHERE org_code IS NULL");
            }else{
                values.put("legacyUsers",values.get("totalUsers"));values.put("legacyWorkspaces",values.get("totalWorkspaces"));
            }
            boolean directoryTables=hasTable(c,"MATE_CENTER_DIRECTORY") && hasTable(c,"MATE_CENTER_SYNC_STATE");
            if(directoryTables){count(c,values,"directoryOrganizations","SELECT count(*) FROM mate_center_directory WHERE kind='ORG'");count(c,values,"directoryPeople","SELECT count(*) FROM mate_center_directory WHERE kind='USER'");}
            else{values.put("directoryOrganizations",0);values.put("directoryPeople",0);}
            if(projectedColumns){
                count(c,values,"projectedOrganizations","SELECT count(*) FROM mate_workspace WHERE org_code IS NOT NULL");
                count(c,values,"projectedPeople","SELECT count(*) FROM mate_user WHERE org_code IS NOT NULL");
                count(c,values,"centerMappings","SELECT count(*) FROM mate_center_identity i JOIN mate_user u ON u.id=i.user_id WHERE i.initialized=true AND u.org_code IS NOT NULL");
                count(c,values,"activeOrganizationMemberships","SELECT count(*) FROM mate_workspace_member m JOIN mate_workspace w ON w.id=m.workspace_id WHERE m.deleted=0 AND w.org_code IS NOT NULL");
                count(c,values,"duplicateUsernames","SELECT count(*) FROM (SELECT username FROM mate_user WHERE org_code IS NOT NULL GROUP BY username HAVING count(*)>1) x");
                count(c,values,"unmappedProjectedPeople","SELECT count(*) FROM mate_user u LEFT JOIN mate_center_identity i ON i.user_id=u.id WHERE u.org_code IS NOT NULL AND i.center_user_id IS NULL");
            }else for(String key:List.of("projectedOrganizations","projectedPeople","centerMappings","activeOrganizationMemberships","duplicateUsernames","unmappedProjectedPeople"))values.put(key,0);
            if(directoryTables)try(var s=c.createStatement();var r=s.executeQuery("SELECT cursor,last_success,last_error FROM mate_center_sync_state WHERE id=1")){
                if(r.next()){values.put("cursor",r.getString(1));values.put("lastSuccess",String.valueOf(r.getTimestamp(2)));values.put("lastError",r.getString(3));}
            }else{values.put("cursor",null);values.put("lastSuccess",null);values.put("lastError",null);}
            try(var s=c.createStatement();var r=s.executeQuery(projectedColumns?"SELECT username,org_code,enabled FROM mate_user WHERE org_code IS NOT NULL ORDER BY username":"SELECT username,NULL,enabled FROM mate_user WHERE 1=0")){
                var people=new ArrayList<String>();while(r.next())people.add("{\"username\":\""+escape(r.getString(1))+"\",\"orgCode\":\""+escape(r.getString(2))+"\",\"enabled\":"+r.getBoolean(3)+"}");
                values.put("people",people);
            }
            c.rollback();System.out.println(json(values));
        }
    }
    static void count(Connection c,Map<String,Object> out,String key,String sql)throws Exception{try(var s=c.createStatement();var r=s.executeQuery(sql)){r.next();out.put(key,r.getLong(1));}}
    static boolean hasColumn(Connection c,String table,String column)throws Exception{try(var s=c.prepareStatement("SELECT count(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE UPPER(TABLE_NAME)=? AND UPPER(COLUMN_NAME)=?")){s.setString(1,table.toUpperCase());s.setString(2,column.toUpperCase());try(var r=s.executeQuery()){r.next();return r.getLong(1)==1;}}}
    static boolean hasTable(Connection c,String table)throws Exception{try(var s=c.prepareStatement("SELECT count(*) FROM INFORMATION_SCHEMA.TABLES WHERE UPPER(TABLE_NAME)=?")){s.setString(1,table.toUpperCase());try(var r=s.executeQuery()){r.next();return r.getLong(1)==1;}}}
    static String json(Map<String,Object> values){var parts=new ArrayList<String>();for(var e:values.entrySet()){
        String v;if(e.getValue()==null)v="null";else if(e.getValue() instanceof Number || e.getValue() instanceof Boolean)v=e.getValue().toString();else if(e.getValue() instanceof List<?> l)v="["+String.join(",",l.stream().map(Object::toString).toList())+"]";else v="\""+escape(e.getValue().toString())+"\"";
        parts.add("\""+e.getKey()+"\":"+v);}return "{"+String.join(",",parts)+"}";}
    static String escape(String value){return value==null?"":value.replace("\\","\\\\").replace("\"","\\\"");}
}
