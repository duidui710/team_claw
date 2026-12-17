package com.ciic.platform;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.CapabilityModels.*;
@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class ProductResourcesDatabaseTest {
 CapabilityDatabaseTest f;ProductResources product;
 @BeforeEach void setup(){f=new CapabilityDatabaseTest();f.setup();product=new ProductResources(f.catalog);}
 @Test void versionsAreImmutableAndShareNoPlainCredential(){String base=f.catalog.upstream(f.actor,new UpstreamInput("fixed","localhost",18871,"HTTP",AuthMode.FIXED_UPSTREAM_CREDENTIAL,"Bearer private-fixture-only"),"fixed").get("upstreamId").toString();var next=product.createVersion(f.actor,base,"v".repeat(128),new UpstreamInput("next","next.local",443,"HTTPS",AuthMode.FIXED_UPSTREAM_CREDENTIAL,null));String id=next.get("upstreamId").toString();assertEquals("localhost",f.catalog.upstreamGet(f.actor,base).get("host"));assertEquals("next.local",next.get("host"));assertFalse(encode(product.upstreamVersions(f.actor,id)).contains("private-fixture-only"));assertEquals(2,((List<?>)product.upstreamVersions(f.actor,base).get("items")).size());assertEquals(next,product.createVersion(f.actor,base,"v".repeat(128),new UpstreamInput("next","next.local",443,"HTTPS",AuthMode.FIXED_UPSTREAM_CREDENTIAL,null)));assertEquals("Bearer private-fixture-only",f.vault.decrypt(f.db.queryForObject("SELECT encrypted_credential FROM upstream WHERE id=?",String.class,id),id));}
 @Test void creatingVersionCannotChangePublishedReferences(){var rev=f.frozen();f.db.update("UPDATE capability SET active_revision_id=?,status='PUBLISHED' WHERE id=?",rev.get("revisionId"),f.cap);String before=f.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,rev.get("revisionId"));assertEquals(1,product.impact(f.actor,f.up).get("activeReferenceCount"));var next=product.createVersion(f.actor,f.up,"version",new UpstreamInput("new","localhost",18872,"HTTP",AuthMode.GATEWAY_ONLY,null));assertEquals(0,product.impact(f.actor,next.get("upstreamId").toString()).get("activeReferenceCount"));assertEquals(before,f.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,rev.get("revisionId")));}
 @Test void foreignUserCannotReadVersionsOrReuseCredentials(){String other=KeyVault.id("user");f.db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,'USER')",other,other,"no-login");assertEquals(404,assertThrows(ApiException.class,()->product.upstreamVersions(other,f.up)).status);assertEquals(404,assertThrows(ApiException.class,()->product.createVersion(other,f.up,"x",new UpstreamInput("bad","localhost",80,"HTTP",AuthMode.GATEWAY_ONLY,null))).status);}
 @Test void firstReviewRequiresReasonOnRejectionAndRetainsIt(){var r=f.frozen();String id=r.get("revisionId").toString();f.catalog.reviewRequest(f.actor,f.cap,id,2);assertEquals(422,assertThrows(ApiException.class,()->product.review(f.actor,f.cap,id,3,false,"")).status);assertEquals("REJECTED",product.review(f.actor,f.cap,id,3,false,"请补充接口说明").get("reviewState"));assertEquals("请补充接口说明",f.db.queryForObject("SELECT reason FROM product_decision_note WHERE resource_id=?",String.class,id));}
 @Test void usageRejectionNeverCallsGatewayAndQueueDisappears(){String app=KeyVault.id("app"),grant=KeyVault.id("grant");f.db.update("INSERT INTO application(id,owner_id,name) VALUES(?,?,'consumer')",app,f.actor);f.db.update("INSERT INTO capability_grant(id,app_id,capability_id,scope_json,state) VALUES(?,?,?,'[]','REQUESTED')",grant,app,f.cap);var pages=new PagedQueries(f.db,f.vault,new ResourceAccess(f.db));assertTrue(pages.reviews(f.actor,Map.of("kind","usage")).items().stream().anyMatch(x->grant.equals(x.get("grantId"))));assertEquals("REJECTED",product.rejectUsage(f.actor,grant,1,"说明不足").get("state"));assertFalse(pages.reviews(f.actor,Map.of("kind","usage")).items().stream().anyMatch(x->grant.equals(x.get("grantId"))));assertEquals(0,f.db.queryForObject("SELECT COUNT(*) FROM capability_job WHERE capability_id=?",Integer.class,f.cap));}
 @Test void retiredFixtureLeavesHistoricalLookupButNotResourceSelection(){f.db.update("INSERT INTO upstream_retirement(upstream_id,retired_by,reason) VALUES(?,?,?)",f.up,f.actor,"owned fixture cleanup");var pages=new PagedQueries(f.db,f.vault,new ResourceAccess(f.db));assertTrue(pages.upstreams(f.actor,Map.of("q","local")).items().stream().noneMatch(x->f.up.equals(x.get("upstreamId"))));assertTrue(f.catalog.upstreamList(f.actor).stream().noneMatch(x->f.up.equals(x.get("upstreamId"))));assertEquals(f.up,f.catalog.upstreamGet(f.actor,f.up).get("upstreamId"));assertTrue(pages.upstreams(f.actor,Map.of("includeRetired","true","q","local")).items().stream().anyMatch(x->f.up.equals(x.get("upstreamId"))));}
 @Test void resourceSelectionShowsLiveOverrideAndRetainsOriginalVersionDefinition(){var n=new CapabilityNativeAdapter(f.catalog,new NativeCaptureConfiguration(false,""),false,"","");String name="platform-upstream-"+f.up.replace("-","");GatewaySourceRuntime.save(n,f.actor,name,Map.of("name",name,"type","dns","domain","live.local","port",19001,"protocol","http"));var pages=new PagedQueries(f.db,f.vault,new ResourceAccess(f.db));var row=pages.upstreams(f.actor,Map.of("q","local")).items().stream().filter(x->f.up.equals(x.get("upstreamId"))).findFirst().orElseThrow();assertEquals("live.local",row.get("host"));assertEquals(19001,((Number)row.get("port")).intValue());var history=(List<?>)product.upstreamVersions(f.actor,f.up).get("items");assertEquals("localhost",((Map<?,?>)history.getFirst()).get("host"));}
 @Test void sameNamedUpstreamVersionsAreDistinguishableInThePagedList(){
  var pages=new PagedQueries(f.db,f.vault,new ResourceAccess(f.db));
  var initial=pages.upstreams(f.actor,Map.of("q","local")).items().stream().filter(x->f.up.equals(x.get("upstreamId"))).findFirst().orElseThrow();
  assertEquals(1,((Number)initial.get("versionNumber")).intValue());
  String next=product.createVersion(f.actor,f.up,"version-same-name",new UpstreamInput("local","localhost",18871,"HTTP",AuthMode.PASS_THROUGH,null)).get("upstreamId").toString();
  var rows=pages.upstreams(f.actor,Map.of("q","local")).items();
  assertEquals(1,((Number)rows.stream().filter(x->f.up.equals(x.get("upstreamId"))).findFirst().orElseThrow().get("versionNumber")).intValue());
  assertEquals(2,((Number)rows.stream().filter(x->next.equals(x.get("upstreamId"))).findFirst().orElseThrow().get("versionNumber")).intValue());
 }
 @Test void removedSourceIsExcludedBeforeOptionPaginationAndKeptInHistory(){
  String search="selector-"+UUID.randomUUID();
  var registered=new UpstreamInput(search+" 当前","maas.example.test",443,"HTTPS",AuthMode.PASS_THROUGH,null);
  var historical=new UpstreamInput(search+" 历史","maas.example.test",443,"HTTPS",AuthMode.PASS_THROUGH,null);
  var version=new UpstreamInput(search+" 草稿","maas.example.test",443,"HTTPS",AuthMode.PASS_THROUGH,null);
  var liveIdentity=new NativeRegistryLink("selected-target","selected-parent",NativeRegistryLink.SCOPE,"current");
  var live=GatewayResourceDirectory.link(f.catalog,f.actor,"live.provider",null,"live-provider",registered,liveIdentity).get("upstreamId");
  var draft=f.catalog.upstream(f.actor,version,"upstream-draft").get("upstreamId");
  var missing=GatewayResourceDirectory.link(f.catalog,f.actor,"removed-source",null,"removed-source",historical).get("upstreamId");
  var pages=new PagedQueries(f.db,f.vault,new ResourceAccess(f.db));
  var stale=GatewayResourceDirectory.link(f.catalog,f.actor,"live.provider",null,"stale-entry",
   new UpstreamInput(search+" 旧关联","maas.example.test",443,"HTTPS",AuthMode.PASS_THROUGH,null),
   new NativeRegistryLink("selected-target","selected-parent",NativeRegistryLink.SCOPE,"before")).get("upstreamId");
  var activeSources=new GatewaySourceRuntime.Selection("selected-target","selected-parent",Map.of("live.provider","current"),".test.svc.cluster.local");
  var first=pages.upstreams(f.actor,Map.of("q",search,"limit","1"),activeSources);
  assertTrue(first.hasMore());
  assertEquals(1,first.items().size());
  var second=pages.upstreams(f.actor,Map.of("q",search,"limit","1","cursor",first.nextCursor()),activeSources);
  assertFalse(second.hasMore());
  assertEquals(Set.of(live,draft),Set.of(first.items().getFirst().get("upstreamId"),second.items().getFirst().get("upstreamId")));
  assertEquals(4,pages.upstreams(f.actor,Map.of("q",search)).items().size());
  assertEquals(NativeRegistryLink.State.CHANGED,activeSources.state(GatewaySourceRuntime.binding(f.catalog,stale.toString())));
  assertEquals(historical.name(),f.catalog.upstreamGet(f.actor,missing.toString()).get("name"));
 }
 @Test void serviceKeyUpdateKeepsTheConnectionAndRejectsStaleWrites(){
  String id=f.catalog.upstream(f.actor,new UpstreamInput("managed","localhost",18871,"HTTP",
    AuthMode.PASS_THROUGH,"Bearer old-fixture-key"),"pass-through").get("upstreamId").toString();
  var changed=product.updateServiceKey(f.actor,id,1,"rotate","Bearer new-fixture-key");
  assertEquals(id,changed.get("upstreamId"));
  assertEquals(2,((Number)changed.get("version")).longValue());
  assertFalse(encode(changed).contains("new-fixture-key"));
  assertEquals("new-fixture-key",NativeServiceCredentials.forUpstream(f.catalog,id));
  assertEquals(changed,product.updateServiceKey(f.actor,id,1,"rotate","Bearer new-fixture-key"));
  assertEquals("VERSION_CONFLICT",assertThrows(ApiException.class,
    ()->product.updateServiceKey(f.actor,id,1,"stale","Bearer stale-fixture-key")).code);
  assertEquals("new-fixture-key",NativeServiceCredentials.forUpstream(f.catalog,id));
  String other=KeyVault.id("user");
  f.db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,'USER')",other,other,"no-login");
  assertEquals(404,assertThrows(ApiException.class,
    ()->product.updateServiceKey(other,id,2,"foreign","Bearer foreign-fixture-key")).status);
 }
 @Test void historicalConnectionCanBeArchivedAndRestoredButCannotBePublishedWhileArchived(){
  var history=f.approved();
  String id=history.get("revisionId").toString();
  long version=((Number)f.catalog.get(f.actor,f.cap).get("version")).longValue();
  product.setUpstreamArchive(f.actor,f.up,1,"archive",true);
  assertEquals(history,f.catalog.revision(f.actor,f.cap,id));
  assertEquals(f.up,f.catalog.upstreamGet(f.actor,f.up).get("upstreamId"));
  assertTrue(f.catalog.upstreamList(f.actor).stream().noneMatch(row->f.up.equals(row.get("upstreamId"))));
  assertEquals("UPSTREAM_ARCHIVED",assertThrows(ApiException.class,
    ()->f.catalog.release(f.actor,f.cap,id,version,"blocked-release",true,false)).code);
  product.setUpstreamArchive(f.actor,f.up,2,"restore",false);
  assertTrue(f.catalog.upstreamList(f.actor).stream().anyMatch(row->f.up.equals(row.get("upstreamId"))));
  f.catalog.release(f.actor,f.cap,id,version,"pending-release",true,false);
  assertEquals("UPSTREAM_OPERATION_IN_PROGRESS",assertThrows(ApiException.class,
    ()->product.setUpstreamArchive(f.actor,f.up,3,"pending-archive",true)).code);
 }
 @Test void publishedConnectionCannotBeArchived(){
  var published=f.frozen();
  f.db.update("UPDATE capability SET active_revision_id=?,status='PUBLISHED' WHERE id=?",published.get("revisionId"),f.cap);
  assertEquals("UPSTREAM_IN_USE",assertThrows(ApiException.class,
    ()->product.setUpstreamArchive(f.actor,f.up,1,"archive-live",true)).code);
  assertEquals(published.get("revisionId"),f.catalog.get(f.actor,f.cap).get("activeRevisionId"));
 }
 @Test void eachUpstreamAuthenticationModeCompilesToItsCorrespondingGatewayBehavior(){
  var adapter=new CapabilityNativeAdapter(f.catalog,new NativeCaptureConfiguration(false,""),false,"","");
  var job=Map.<String,Object>of("capability_id",f.cap,"revision_id","revision-auth-test");
  for(var mode:AuthMode.values()){
   String credential=mode==AuthMode.FIXED_UPSTREAM_CREDENTIAL?"Bearer synthetic-upstream-only":null;
   String upstream=f.catalog.upstream(f.actor,new UpstreamInput("auth-"+mode,"localhost",18871,"HTTP",mode,credential),"auth-"+mode).get("upstreamId").toString();
   var iface=new Interface("interface-"+mode,"entry","/sample-auth",CapturePlans.Protocol.HTTP,upstream,"/echo",new Probe("POST","{}",200,true),null);
   var route=adapter.route(job,iface,false);var annotations=adapter.map(adapter.map(route.get("metadata")).get("annotations"));
   assertEquals(mode==AuthMode.GATEWAY_ONLY?"Authorization":null,annotations.get("higress.io/request-header-control-remove"));
   assertEquals(mode==AuthMode.FIXED_UPSTREAM_CREDENTIAL?"Authorization "+credential:null,annotations.get("higress.io/request-header-control-update"));
  }
 }

}
