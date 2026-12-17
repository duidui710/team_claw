package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class NativeApplicationAccessDatabaseTest {
 CapabilityDatabaseTest f;String app;List<MarketCapabilities.NativeReference> refs;List<Map<String,Object>> routes,plugins;NativeApplicationAccess access;
 @BeforeEach void setup(){
  f=new CapabilityDatabaseTest();f.setup();app=KeyVault.id("app");f.db.update("INSERT INTO application(id,owner_id,name) VALUES(?,?,'fixture')",app,f.actor);
  refs=new ArrayList<>();routes=new ArrayList<>();var rules=new ArrayList<Object>();String consumer=NativeCredentialGateway.consumer(app);
  for(int i=0;i<105;i++){
   String name="sample-"+i,id="nativecap_"+String.format("%032x",i),uid="uid-"+i;
   refs.add(new MarketCapabilities.NativeReference(id,"routes",name,name,uid,"HTTP",name,"PLATFORM"));routes.add(Map.of("metadata",Map.of("name",name,"uid",uid)));
   rules.add(Map.of("ingress",List.of(name),"config",Map.of("allow",List.of(consumer))));
  }
  plugins=List.of(Map.of("metadata",Map.of("name","key-auth.internal"),"spec",Map.of("defaultConfigDisable",false,"defaultConfig",Map.of("global_auth",false),"matchRules",rules)));
  var connection=new NativeGatewayConnection(new NativeGatewayConnection.Settings(NativeGatewayConnection.Mode.DISABLED,"","","","","","","","","","","",""));
  var inventory=new GatewayInventory(connection,null){@Override List<Map<String,Object>> list(String path){return path.contains("ingresses")?routes:plugins;}};
  access=new NativeApplicationAccess(f.catalog,actor->refs,inventory,new PagedQueries(f.db,f.vault,new ResourceAccess(f.db)));
 }
 @Test void administratorAccessIsPagedWithoutDuplicatingAnExistingApplicationGrant(){
  String existing=refs.getFirst().id();f.db.update("INSERT INTO capability_grant(id,app_id,capability_id,scope_json,state) VALUES(?,?,?,'[]','ACTIVE')",KeyVault.id("grant"),app,existing);
  var ids=new HashSet<String>();String cursor=null;boolean more;
  do{var query=new HashMap<String,String>();query.put("limit","20");if(cursor!=null)query.put("cursor",cursor);var page=access.page(f.actor,app,query);
   for(var row:page.items()){assertTrue(ids.add(row.get("capabilityId").toString()));assertEquals("ADMIN_CONFIGURED",row.get("origin"));assertEquals("ALLOWED",row.get("nativeAccessConfiguration"));}
   cursor=page.nextCursor();more=page.hasMore();
  }while(more);
  assertEquals(104,ids.size());assertFalse(ids.contains(existing));
 }
 @Test void directAccessAfterAnOldRequestIsVisibleOnBothPagesWithoutDuplicatingAnActiveGrant(){
  var ref=refs.getFirst();refs=new ArrayList<>(List.of(ref));String grant=KeyVault.id("grant");
  f.db.update("INSERT INTO capability_grant(id,app_id,capability_id,scope_json,state) VALUES(?,?,?,'[]','REVOKED')",grant,app,ref.id());
  for(String state:List.of("REVOKED","REJECTED","REQUESTED")){
   f.db.update("UPDATE capability_grant SET state=? WHERE id=?",state,grant);
   assertEquals(List.of(ref.id()),access.page(f.actor,app,Map.of()).items().stream().map(x->x.get("capabilityId")).toList(),state);
   assertEquals(List.of(app),access.capabilityPage(f.actor,ref.id(),Map.of()).page().items().stream().map(x->x.get("applicationId")).toList(),state);
  }
  for(String state:List.of("ACTIVE","APPLYING","REVOKING")){
   f.db.update("UPDATE capability_grant SET state=? WHERE id=?",state,grant);
   assertTrue(access.page(f.actor,app,Map.of()).items().isEmpty(),state);
   assertTrue(access.capabilityPage(f.actor,ref.id(),Map.of()).page().items().isEmpty(),state);
  }
 }
 @Test void anotherUserCannotSeeTheApplicationsAccess(){
  String other=KeyVault.id("user");f.db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,'USER')",other,other,"no-login");
  assertEquals(404,assertThrows(ApiException.class,()->access.page(other,app,Map.of())).status);
 }
 @Test void unrecognizedRulesReportUnavailableInsteadOfHidingPossibleAccess(){
  plugins=List.of(Map.of("metadata",Map.of("name","key-auth.internal"),"spec",Map.of("matchRules",List.of(Map.of("domain",List.of("example.test"))))));
  assertEquals("NATIVE_ACCESS_UNAVAILABLE",assertThrows(ApiException.class,()->access.page(f.actor,app,Map.of())).code);
 }
 @Test void capabilityAdministratorAccessShowsCurrentDirectGrantsWithPaginationAndNoDuplicates(){
  var ref=refs.getFirst();var apps=new ArrayList<String>();apps.add(app);
  for(int i=0;i<104;i++){String id=KeyVault.id("app");f.db.update("INSERT INTO application(id,owner_id,name) VALUES(?,?,?)",id,f.actor,"direct-"+i);apps.add(id);}
  var allow=apps.stream().map(NativeCredentialGateway::consumer).toList();
  plugins=List.of(Map.of("metadata",Map.of("name","key-auth.internal"),"spec",Map.of("defaultConfigDisable",false,"defaultConfig",Map.of("global_auth",false,"consumers",List.of(Map.of("credentials",List.of("Bearer private-value")))),"matchRules",List.of(Map.of("ingress",List.of(ref.physicalName()),"config",Map.of("allow",allow))))));
  String known=apps.getFirst();f.db.update("INSERT INTO capability_grant(id,app_id,capability_id,scope_json,state) VALUES(?,?,?,'[]','ACTIVE')",KeyVault.id("grant"),known,ref.id());
  var actual=new HashSet<String>();String cursor=null;
  do{var query=new HashMap<String,String>();query.put("limit","20");if(cursor!=null)query.put("cursor",cursor);var result=access.capabilityPage(f.actor,ref.id(),query);assertFalse(result.hasUnrestrictedTarget());
   for(var item:result.page().items()){assertTrue(actual.add(item.get("applicationId").toString()));assertEquals("ADMIN_CONFIGURED",item.get("origin"));assertEquals("ALLOWED",item.get("nativeAccessConfiguration"));assertFalse(CapabilityModels.encode(item).contains("private-value"));}
   cursor=result.page().hasMore()?result.page().nextCursor():null;
  }while(cursor!=null);
  assertEquals(104,actual.size());assertFalse(actual.contains(known));
  plugins=List.of(Map.of("metadata",Map.of("name","key-auth.internal"),"spec",Map.of("defaultConfigDisable",false,"defaultConfig",Map.of("global_auth",false),"matchRules",List.of())));
  var unrestricted=access.capabilityPage(f.actor,ref.id(),Map.of());assertTrue(unrestricted.hasUnrestrictedTarget());assertTrue(unrestricted.page().items().isEmpty());
 }
 @Test void capabilityAccessDoesNotExposeAdministratorViewToAnOrdinaryUser(){
  String other=KeyVault.id("user");f.db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,'USER')",other,other,"no-login");
  assertEquals(403,assertThrows(ApiException.class,()->access.capabilityPage(other,refs.getFirst().id(),Map.of())).status);
 }
 @Test void capabilityAccessReportsUncertainNativeRules(){
  plugins=List.of(Map.of("metadata",Map.of("name","key-auth.internal"),"spec",Map.of("matchRules",List.of(Map.of("domain",List.of("example.test"))))));
  assertEquals("NATIVE_ACCESS_UNAVAILABLE",assertThrows(ApiException.class,()->access.capabilityPage(f.actor,refs.getFirst().id(),Map.of())).code);
 }
}
