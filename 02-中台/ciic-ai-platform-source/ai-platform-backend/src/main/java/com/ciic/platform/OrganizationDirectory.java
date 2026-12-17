package com.ciic.platform;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static com.ciic.platform.CapabilityModels.encode;

/** Read-only business projection; snapshots are supplied by trusted adapters, never HTTP clients. */
@Service
public final class OrganizationDirectory {
 public record Node(String externalId,String parentExternalId,String name,boolean active){}
 public record Member(String userId,String externalOrganizationId){}
 public record Snapshot(String source,List<Node> nodes,List<Member> members){}
 public interface Source { Snapshot load(); }
 final JdbcTemplate db;final KeyVault vault;final TransactionTemplate tx;
 OrganizationDirectory(JdbcTemplate db,KeyVault vault,PlatformTransactionManager manager){this.db=db;this.vault=vault;tx=new TransactionTemplate(manager);}
 static boolean identifier(String id,int max){return id!=null&&id.length()<=max&&id.matches("[A-Za-z0-9][A-Za-z0-9._:-]*");}
 static ApiException invalid(){return new ApiException(422,"INVALID_DIRECTORY","组织投影输入无效");}
 public static String id(String source,String external){try{return "org_"+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((source+"\u0000"+external).getBytes(StandardCharsets.UTF_8))).substring(0,32);}catch(Exception e){throw new IllegalStateException(e);}}
 public long applyTrustedSnapshot(Snapshot input,long expectedVersion){
  if(input==null||!identifier(input.source(),64)||input.nodes()==null||input.members()==null||input.nodes().size()>1000||input.members().size()>10000)throw invalid();
  var nodes=new TreeMap<String,Node>();for(var n:input.nodes()){if(n==null||!identifier(n.externalId(),128)||n.name()==null||n.name().isBlank()||n.name().length()>128||nodes.putIfAbsent(n.externalId(),n)!=null)throw invalid();}
  var ancestors=new TreeMap<String,List<String>>();var effective=new HashMap<String,Boolean>();
  for(var n:nodes.values()){var path=new ArrayList<String>();var seen=new HashSet<String>();Node at=n;boolean active=true;
   while(at!=null){if(!seen.add(at.externalId())||path.size()>=32)throw invalid();path.add(at.externalId());active&=at.active();String parent=at.parentExternalId();if(parent!=null&&!nodes.containsKey(parent))throw invalid();at=parent==null?null:nodes.get(parent);}
   ancestors.put(n.externalId(),path);effective.put(n.externalId(),active);
  }
  var members=new TreeMap<String,Member>();for(var m:input.members())if(m==null||!identifier(m.userId(),64)||!nodes.containsKey(m.externalOrganizationId())||members.putIfAbsent(m.userId(),m)!=null)throw invalid();
  String digest=vault.fingerprint(encode(List.of(input.source(),nodes.values(),members.values())));
  return tx.execute(s->{
   var current=db.queryForMap("SELECT * FROM organization_projection_state WHERE id=1 FOR UPDATE");long version=((Number)current.get("version")).longValue();
   if(current.get("source")!=null&&!input.source().equals(current.get("source")))throw new ApiException(409,"DIRECTORY_SOURCE_CONFLICT","组织来源改变需显式迁移");
   if(version==expectedVersion+1&&digest.equals(current.get("snapshot_digest")))return version;
   if(version!=expectedVersion)throw new ApiException(409,"VERSION_CONFLICT","组织投影版本已变化");
   for(String user:members.keySet())if(db.queryForObject("SELECT COUNT(*) FROM platform_user WHERE id=?",Integer.class,user)!=1)throw invalid();
   // Preserve missing nodes as inactive references; never delete resource ownership or grants.
   db.update("UPDATE organization_projection SET active=FALSE");db.update("DELETE FROM organization_ancestor");db.update("DELETE FROM user_organization");
   var nodeRows=new ArrayList<Object[]>();var paths=new ArrayList<Object[]>();var memberRows=new ArrayList<Object[]>();
   for(var n:nodes.values()){String internal=id(input.source(),n.externalId()),parent=n.parentExternalId()==null?null:id(input.source(),n.parentExternalId());boolean active=effective.get(n.externalId());nodeRows.add(new Object[]{internal,n.externalId(),parent,n.name(),active,parent,n.name(),active});for(String a:ancestors.get(n.externalId()))paths.add(new Object[]{id(input.source(),a),internal});}
   for(var m:members.values())memberRows.add(new Object[]{m.userId(),id(input.source(),m.externalOrganizationId())});
   db.batchUpdate("INSERT INTO organization_projection(id,external_id,parent_id,name,active) VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE parent_id=?,name=?,active=?",nodeRows);
   db.batchUpdate("INSERT INTO organization_ancestor(ancestor_id,descendant_id) VALUES(?,?)",paths);
   db.batchUpdate("INSERT INTO user_organization(user_id,organization_id) VALUES(?,?)",memberRows);
   db.update("UPDATE organization_projection_state SET source=?,version=version+1,snapshot_digest=?,synced_at=CURRENT_TIMESTAMP(6) WHERE id=1",input.source(),digest);
   return version+1;
  });
 }
 public Map<String,Object> read(String actor){
  if(db.queryForObject("SELECT COUNT(*) FROM platform_user WHERE id=? AND status='ACTIVE'",Integer.class,actor)==0)throw new ApiException(403,"FORBIDDEN","账户不可用");
  return tx.execute(s->{var state=db.queryForMap("SELECT source,version,synced_at AS syncedAt FROM organization_projection_state WHERE id=1");if(state.get("syncedAt") instanceof java.sql.Timestamp t)state.put("syncedAt",t.toInstant().toString());else if(state.get("syncedAt") instanceof java.time.LocalDateTime t)state.put("syncedAt",t.toInstant(java.time.ZoneOffset.UTC).toString());state.put("organizations",db.queryForList("SELECT id AS organizationId,parent_id AS parentId,name FROM organization_projection WHERE active=TRUE ORDER BY id"));return state;});
 }
}
