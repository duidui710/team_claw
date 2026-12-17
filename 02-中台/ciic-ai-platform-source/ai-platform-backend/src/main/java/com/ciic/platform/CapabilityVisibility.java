package com.ciic.platform;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import static com.ciic.platform.CapabilityModels.*;

/** One SQL visibility predicate shared by detail/list/paging; visibility never grants app access. */
@Service
public final class CapabilityVisibility {
 public static final String VISIBLE="EXISTS (SELECT 1 FROM platform_user p WHERE p.id=? AND p.status='ACTIVE' AND (p.role='PLATFORM_ADMIN' OR c.owner_id=p.id OR (c.active_revision_id IS NOT NULL AND c.status IN ('PUBLISHED','PUBLISHING','UNPUBLISHING') AND (c.visibility='PLATFORM' OR (c.visibility='ORGANIZATIONS' AND EXISTS (SELECT 1 FROM capability_visible_organization v JOIN organization_projection root ON root.id=v.organization_id AND root.active=TRUE JOIN organization_ancestor a ON a.ancestor_id=root.id JOIN user_organization m ON m.organization_id=a.descendant_id JOIN organization_projection leaf ON leaf.id=m.organization_id AND leaf.active=TRUE WHERE v.capability_id=c.id AND m.user_id=p.id))))))";
 final CapabilityCatalog catalog;final JdbcTemplate db;
 CapabilityVisibility(CapabilityCatalog catalog,JdbcTemplate db){this.catalog=catalog;this.db=db;}
 public Map<String,Object> set(String actor,String cap,long version,Visibility visibility,List<String> organizations){
  if(visibility==null||organizations==null||organizations.size()>32||new HashSet<>(organizations).size()!=organizations.size()||organizations.stream().anyMatch(x->x==null||!x.matches("org_[a-f0-9]{32}"))||((visibility==Visibility.ORGANIZATIONS)!=!organizations.isEmpty()))throw new ApiException(422,"INVALID_VISIBILITY","可见组织范围无效");
  return catalog.tx.execute(s->{var current=catalog.owned(actor,cap,true);catalog.requireRevisionManaged(cap);catalog.expected(current,version);catalog.idle(current);
   db.queryForMap("SELECT id FROM organization_projection_state WHERE id=1 FOR UPDATE");
   for(String org:organizations)if(db.queryForObject("SELECT COUNT(*) FROM organization_projection WHERE id=? AND active=TRUE",Integer.class,org)!=1)throw new ApiException(422,"UNKNOWN_ORGANIZATION","组织不存在或已停用");
   db.update("DELETE FROM capability_visible_organization WHERE capability_id=?",cap);for(String org:new TreeSet<>(organizations))db.update("INSERT INTO capability_visible_organization VALUES(?,?)",cap,org);
   db.update("UPDATE capability SET visibility=?,version=version+1 WHERE id=?",visibility.name(),cap);catalog.audit(actor,"capability.visibility.update",cap);return catalog.get(actor,cap);
  });
 }
}
