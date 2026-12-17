import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;

/** Recovery diagnostics: emits column counts, never skill contents or identities. */
class PortalSkillDiff {
    static Map<String,Map<String,String>> read(String directory) throws Exception {
        Path root=Path.of(directory).toRealPath();
        if(!root.getParent().toString().endsWith("/.runtime/user-center") ||
                !(root.getFileName().toString().equals("portal") || root.getFileName().toString().matches("portal-recovery-[a-f0-9]{10}")))throw new IllegalArgumentException("Private copies only");
        var result=new TreeMap<String,Map<String,String>>();
        try(var connection=DriverManager.getConnection("jdbc:h2:file:"+root.resolve("database/portal")+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;AUTO_SERVER=TRUE;IFEXISTS=TRUE",System.getenv().getOrDefault("INVENTORY_DB_USERNAME","sa"),System.getenv().getOrDefault("INVENTORY_DB_PASSWORD",""));var statement=connection.createStatement();var rows=statement.executeQuery("SELECT * FROM mate_skill")){
            while(rows.next()){
                var fields=new TreeMap<String,String>();
                for(int i=1;i<=rows.getMetaData().getColumnCount();i++)fields.put(rows.getMetaData().getColumnName(i),rows.getString(i));
                result.put(rows.getString("id"),fields);
            }
        }
        return result;
    }
    public static void main(String[] args) throws Exception {
        if(args.length!=2)throw new IllegalArgumentException("Expected two private portal directories");
        var first=read(args[0]);var second=read(args[1]);int missing=0,added=0,changed=0;var columns=new TreeMap<String,Integer>();var semantic=new TreeMap<String,Integer>();var paths=new TreeMap<String,Integer>();var transitions=new TreeMap<String,Integer>();var json=new ObjectMapper();
        for(var entry:first.entrySet()){
            var other=second.get(entry.getKey());if(other==null){missing++;continue;}
            boolean different=false;
            for(var field:entry.getValue().entrySet())if(!Objects.equals(field.getValue(),other.get(field.getKey()))){
                columns.merge(field.getKey(),1,Integer::sum);different=true;boolean same=false;
                transitions.merge(field.getKey()+":"+kind(field.getValue())+"->"+kind(other.get(field.getKey())),1,Integer::sum);
                if(field.getKey().endsWith("_json") && field.getValue()!=null && other.get(field.getKey())!=null){
                    try{var a=json.readTree(field.getValue());var b=json.readTree(other.get(field.getKey()));same=a.equals(b);diff(a,b,field.getKey(),paths);}catch(Exception ignored){}
                }
                if(!same)semantic.merge(field.getKey(),1,Integer::sum);
            }
            if(different)changed++;
        }
        for(var id:second.keySet())if(!first.containsKey(id))added++;
        System.out.println(json.writeValueAsString(Map.of("changedRows",changed,"missingRows",missing,"addedRows",added,
                "changedColumnCounts",columns,"semanticChangedColumnCounts",semantic,"changedJsonPaths",paths,"valueKinds",transitions)));
    }
    static String kind(String value){return value==null?"null":value.isBlank()?"blank":"present";}
    static void diff(JsonNode first,JsonNode second,String path,Map<String,Integer> result){
        if(Objects.equals(first,second))return;
        if(first!=null && second!=null && first.isObject() && second.isObject()){
            var names=new TreeSet<String>();first.fieldNames().forEachRemaining(names::add);second.fieldNames().forEachRemaining(names::add);
            for(String name:names)diff(first.get(name),second.get(name),path+"."+name,result);
        }else if(first!=null && second!=null && first.isArray() && second.isArray() && first.size()==second.size()){
            for(int i=0;i<first.size();i++)diff(first.get(i),second.get(i),path+"["+i+"]",result);
        }else result.merge(path,1,Integer::sum);
    }
}
