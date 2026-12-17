package com.ciic.platform;
import java.util.*;import org.junit.jupiter.api.*;import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;import static org.junit.jupiter.api.Assertions.*;import static com.ciic.platform.CapabilityModels.*;
@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true") class ConsoleAiRoutesDatabaseTest {
 ConsoleRouteWriteDatabaseTest f;ConsoleAiRoutes ai;AiRouting pool;
 @BeforeEach void setup()throws Exception{f=new ConsoleRouteWriteDatabaseTest();f.setup();f.f.db.update("UPDATE capability SET type='MODEL' WHERE id=?",f.f.cap);String rev=f.f.db.queryForObject("SELECT active_revision_id FROM capability WHERE id=?",String.class,f.f.cap);var snapshot=GatewayInventory.map(ConsoleRouteOptions.decodeObject(f.f.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,rev)));var i=GatewayInventory.map(((List<?>)snapshot.get("interfaces")).getFirst());i.put("protocol","MODEL");i.put("path","/sample-"+f.f.cap+"/v1/chat/completions");f.nativeRoute.put("path",Map.of("matchType","EQUAL","matchValue",i.get("path"),"caseSensitive",true));f.f.db.update("UPDATE upstream SET auth_mode='FIXED_UPSTREAM_CREDENTIAL',encrypted_credential=? WHERE id=?",f.f.vault.encrypt("Bearer fixture-ai",f.f.up),f.f.up);i.remove("upstreamId");i.remove("upstreamPath");pool=new AiRouting("logical",List.of(new AiDeployment("a",f.f.up,"/v1/chat/completions","model-a",50),new AiDeployment("b",f.f.up,"/v1/chat/completions","model-b",50)),new AiSessionAffinity(true),new AiLoadBalancing("LEAST_BUSY"));i.put("aiRouting",pool);GatewayInventory.map(i.get("probe")).put("body","{\"model\":\"logical\"}");f.f.db.update("UPDATE capability_revision SET snapshot_json=? WHERE id=?",encode(snapshot),rev);f.nativeRoute.put("proxyNextUpstream",Map.of("enabled",true,"conditions",List.of("off")));ai=new ConsoleAiRoutes(f.ops);}
 @AfterEach void close(){f.close();}
 @Test void nativeModelProjectionUsesStableDeploymentsAndRealMappings(){var row=ai.project(f.f.actor,f.name);assertEquals(2,((List<?>)row.get("upstreams")).size());assertEquals("logical",GatewayInventory.map(((List<?>)row.get("modelPredicates")).getFirst()).get("matchValue"));var providers=new LinkedHashMap<String,ConsoleAiRoutes.Provider>();ai.providers().forEach((key,p)->{if(p.route().equals(f.name))providers.put(key,p);});assertEquals(2,providers.size());assertEquals(Set.of("model-a","model-b"),providers.values().stream().map(p->p.deployment().upstreamModel()).collect(java.util.stream.Collectors.toSet()));assertTrue(providers.values().stream().allMatch(p->ai.provider(f.f.actor,p).get("tokens").equals(List.of(GatewaySafeView.HIDDEN))));}
 @Test void machineProviderReadsOnlyBoundIngressWithoutConsole() {
  var p=ai.providers().values().stream().filter(x->x.route().equals(f.name)).findFirst().orElseThrow();
  var labels=Map.of("platform.ciic.com/managed-by",f.n.connection.managedBy,"platform.ciic.com/capability",f.f.cap);
  var metadata=new LinkedHashMap<String,Object>(Map.of("uid","fixture-uid","resourceVersion","25","labels",labels));
  Map<String,Object> document=Map.of("metadata",metadata);
  var reads=new ArrayList<String>();
  var deleted=new java.util.concurrent.atomic.AtomicBoolean();
  var writer=new CapabilityNativeAdapter(f.f.catalog,f.n.hashing,f.n.connection){
   @Override Map<String,Object> request(String path,String method,Object body){
    assertEquals(connection.ingress()+f.name,path);
    assertEquals("GET",method);
    assertNull(body);
    reads.add(path);
    return deleted.get()?null:document;
   }
  };
  f.server.stop(0);
  f.server=null;
  var adapter=new ConsoleAiRoutes(new GatewayConsoleOperations(f.ops.nativeApi,f.ops.inventory,f.f.catalog,f.n.hashing,writer));
  var matched=adapter.machineProvider(f.f.actor,p);
  assertEquals("MISMATCH",GatewayInventory.map(matched.get(ConsoleBusinessView.FIELD)).get("status"));
  assertEquals(Boolean.TRUE,matched.get("readOnly"));
  assertEquals(Boolean.TRUE,matched.get("platformManaged"));
  assertEquals(List.of(GatewaySafeView.HIDDEN),matched.get("tokens"));
  assertFalse(matched.containsKey("version"));
  assertFalse(encode(matched).contains("fixture-ai"));
  assertTrue(NativeProviderLocation.from(writer.connection.namespace,null).locate(matched).isEmpty());
  metadata.put("uid","replacement-uid");
  var replaced=adapter.machineProvider(f.f.actor,p);
  assertEquals(ConsoleBusinessView.unverified(),replaced.get(ConsoleBusinessView.FIELD));
  deleted.set(true);
  assertEquals(ConsoleBusinessView.unverified(),adapter.machineProvider(f.f.actor,p).get(ConsoleBusinessView.FIELD));
  assertEquals(3,reads.size());
  assertEquals("fixture-uid",ConsolePublishedRoutes.at(f.ops,f.name).uid());
 }
 @Test void nativeFormPublishesSameInterfaceWithMappingWeightsAndAffinityPreserved(){var input=ai.project(f.f.actor,f.name);var rows=new ArrayList<Map<String,Object>>();int index=0;for(Object raw:(List<?>)input.get("upstreams")){var row=new LinkedHashMap<>(GatewayInventory.map(raw));row.put("weight",index++==0?25:75);row.put("modelMapping",Map.of("renamed","new-"+index));rows.add(row);}input.put("upstreams",rows);input.put("modelPredicates",List.of(Map.of("matchType","EQUAL","matchValue","renamed")));var op=ai.write(f.f.actor,"PUT","/v1/ai/routes/"+f.name,input).orElseThrow();var next=decode(f.f.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,op.get("revisionId"))).interfaces().getFirst();assertEquals(f.iface,next.interfaceId());assertEquals("renamed",next.aiRouting().logicalModel());assertEquals(List.of(25,75),next.aiRouting().deployments().stream().map(AiDeployment::weight).toList());assertEquals(pool.sessionAffinity(),next.aiRouting().sessionAffinity());assertEquals(pool.loadBalancing(),next.aiRouting().loadBalancing());assertEquals("renamed",GatewayInventory.map(ConsoleRouteOptions.decodeObject(next.probe().body())).get("model"));assertEquals("ACTIVE",f.f.db.queryForObject("SELECT state FROM capability_grant WHERE id=?",String.class,f.grant));assertEquals(0,f.nativeWrites);}
 @Test void staleNativeFormDoesNotReserve(){var input=ai.project(f.f.actor,f.name);f.nativeRoute.put("version","changed");assertEquals("VERSION_CONFLICT",assertThrows(ApiException.class,()->ai.write(f.f.actor,"PUT","/v1/ai/routes/"+f.name,input)).code);}
 @Test void unsupportedFallbackAndAmbiguousModelsAreRejected(){var input=ai.project(f.f.actor,f.name);input.put("fallbackConfig",Map.of("enabled",true));assertThrows(ApiException.class,()->ai.write(f.f.actor,"PUT","/v1/ai/routes/"+f.name,input));input.put("fallbackConfig",Map.of("enabled",false));input.put("modelPredicates",List.of(Map.of("matchType","PREFIX","matchValue","logical")));assertThrows(ApiException.class,()->ai.write(f.f.actor,"PUT","/v1/ai/routes/"+f.name,input));}
 @Test void providerEndpointEditCreatesVersionAndPreservesOtherDeployments(){var p=ai.providers().values().stream().filter(x->x.route().equals(f.name)).findFirst().orElseThrow();var input=ai.provider(f.f.actor,p);input.put("rawConfigs",new LinkedHashMap<>(GatewayInventory.map(input.get("rawConfigs"))));GatewayInventory.map(input.get("rawConfigs")).put("openaiCustomUrl","http://localhost:18872/v1/chat/completions");var op=new ConsoleAiProviderWrite(ai).submit(f.f.actor,p,input);var next=decode(f.f.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,op.get("revisionId"))).interfaces().getFirst().aiRouting();var changed=next.deployments().stream().filter(d->d.deploymentId().equals(p.deployment().deploymentId())).findFirst().orElseThrow();assertNotEquals(f.f.up,changed.upstreamId());assertEquals(18872,((Number)f.f.catalog.upstreamGet(f.f.actor,changed.upstreamId()).get("port")).intValue());assertTrue(next.deployments().stream().filter(d->!d.deploymentId().equals(changed.deploymentId())).allMatch(d->d.upstreamId().equals(f.f.up)));assertEquals("Bearer fixture-ai",f.f.vault.decrypt(f.f.db.queryForObject("SELECT encrypted_credential FROM upstream WHERE id=?",String.class,changed.upstreamId()),changed.upstreamId()));assertEquals(0,f.nativeWrites);}
 @Test void providerStaleAndUnsupportedSettingsCannotCreateSourceVersions(){var p=ai.providers().values().stream().filter(x->x.route().equals(f.name)).findFirst().orElseThrow();var input=ai.provider(f.f.actor,p);int count=f.f.db.queryForObject("SELECT COUNT(*) FROM upstream",Integer.class);input.put("version","stale");var stale=input;assertThrows(ApiException.class,()->new ConsoleAiProviderWrite(ai).submit(f.f.actor,p,stale));input=ai.provider(f.f.actor,p);input.put("proxyName","ignored-proxy");var unsupported=input;assertThrows(ApiException.class,()->new ConsoleAiProviderWrite(ai).submit(f.f.actor,p,unsupported));assertEquals(count,f.f.db.queryForObject("SELECT COUNT(*) FROM upstream",Integer.class));}

 @Test void nativeAiPolicyAliasResolvesOnlyAnActualBoundModelRoute(){assertEquals("/v1/routes/"+f.name+"/plugin-instances",ai.nativePath("/v1/routes/ai-route-"+f.name+".internal/plugin-instances"));String unknown="/v1/routes/ai-route-platform-route-unknown.internal/plugin-instances";assertEquals(unknown,ai.nativePath(unknown));assertEquals("/v1/routes/ai-route-chat.internal",ai.nativePath("/v1/routes/ai-route-chat.internal"));}

}
