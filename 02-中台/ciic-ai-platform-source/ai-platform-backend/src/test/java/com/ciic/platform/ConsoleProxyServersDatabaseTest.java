package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class ConsoleProxyServersDatabaseTest {
 ConsoleRouteWriteDatabaseTest fixture;
 ProxyBridgeFixture nativeBridge;
 ConsoleProxyServers proxies;
 NativeConsoleClient oldConsole;

 @BeforeEach void setup() throws Exception {
  fixture=new ConsoleRouteWriteDatabaseTest();fixture.setup();nativeBridge=new ProxyBridgeFixture();
  oldConsole=mock(NativeConsoleClient.class);
  var old=fixture.ops;
  var market=nativeBridge.market(new GatewayConsoleOperations(oldConsole,old.inventory,old.catalog,old.hashing,old.writer));
  proxies=new ConsoleProxyServers(market,new ConsoleServiceSources(market));
 }
 @AfterEach void close(){verifyNoInteractions(oldConsole);fixture.close();}
 String actor(){return fixture.f.actor;}
 String version(){return proxies.list(actor()).getFirst().get("version").toString();}
 Map<String,Object> config(){return Map.of("name","proxy-one","type","http","serverAddress","proxy.invalid","serverPort",8080,"connectTimeout",1200);}
 Map<String,Object> changed(){var value=new LinkedHashMap<>(config());value.put("serverPort",8081);return value;}

 @Test void nativeCrudPreservesOtherRowsAndFieldsAndRequiresFreshLocalVersion(){
  var created=proxies.mutate(actor(),"proxy-one","POST","ABSENT","create",config());
  assertEquals("SUCCEEDED",created.get("state"));
  assertEquals(created,proxies.mutate(actor(),"proxy-one","POST","ABSENT","create",config()));assertEquals(1,nativeBridge.writes);
  var row=nativeBridge.proxies().getFirst();row.put("listenerPort",3130);row.put("futureField",Map.of("untouched",true));nativeBridge.bump();
  String version=version();assertFalse(proxies.list(actor()).getFirst().containsKey("futureField"));
  var other=Map.<String,Object>of("name","proxy-other","listenerPort",3131);
  nativeBridge.proxies(row,other);nativeBridge.spec().put("registries",List.of(Map.of("name","source-other","proxyName","proxy-other")));nativeBridge.bump();
  assertEquals(version,version());
  proxies.mutate(actor(),"proxy-one","PUT",version,"edit",changed());
  assertEquals(8081,nativeBridge.proxies().getFirst().get("serverPort"));
  assertEquals(3130,nativeBridge.proxies().getFirst().get("listenerPort"));
  assertEquals(Map.of("untouched",true),nativeBridge.proxies().getFirst().get("futureField"));
  assertEquals(other,nativeBridge.proxies().getLast());
  assertEquals("VERSION_CONFLICT",assertThrows(ApiException.class,()->proxies.mutate(actor(),"proxy-one","PUT",version,"stale",changed())).code);
  proxies.mutate(actor(),"proxy-one","DELETE",version(),"delete",null);
  assertEquals(List.of(other),nativeBridge.proxies()); assertEquals(3,nativeBridge.writes);
  assertEquals(List.of(Map.of("name","source-other","proxyName","proxy-other")),nativeBridge.spec().get("registries"));
 }
 @Test void referenceAndRoleAreCheckedBeforeWriting(){
  nativeBridge.proxies(config());nativeBridge.spec().put("registries",List.of(Map.of("proxyName","proxy-one")));
  String version=version();assertEquals("PROXY_IN_USE",assertThrows(ApiException.class,()->proxies.mutate(actor(),"proxy-one","DELETE",version,"in-use",null)).code);
  fixture.f.db.update("UPDATE platform_user SET role='USER' WHERE id=?",actor());
  assertEquals(403,assertThrows(ApiException.class,()->proxies.list(actor())).status);
  assertEquals(403,assertThrows(ApiException.class,()->proxies.mutate(actor(),"proxy-one","DELETE",version,"no-admin",null)).status);assertEquals(0,nativeBridge.writes);
 }
 @Test void casFailClosedWhenAdministratorAddsReferenceDuringDelete(){
  nativeBridge.proxies(config());String version=version();
  nativeBridge.beforeWrite=()->{nativeBridge.spec().put("registries",List.of(Map.of("proxyName","proxy-one")));nativeBridge.bump();};
  for(int i=0;i<2;i++)assertEquals("VERSION_CONFLICT",assertThrows(ApiException.class,()->proxies.mutate(actor(),"proxy-one","DELETE",version,"race",null)).code);
  assertEquals(List.of(config()),nativeBridge.proxies());assertEquals(1,nativeBridge.writes);
  assertEquals("PROXY_IN_USE",assertThrows(ApiException.class,()->proxies.mutate(actor(),"proxy-one","DELETE",version,"retry",null)).code);
 }
 @Test void missingOrReplacedBridgeCannotBeRecreatedOrOverwrittenByStaleForm(){
  nativeBridge.proxies(config());String version=version();nativeBridge.metadata().put("uid","new-uid");nativeBridge.bump();
  assertEquals("VERSION_CONFLICT",assertThrows(ApiException.class,()->proxies.mutate(actor(),"proxy-one","PUT",version,"replacement",changed())).code);
  nativeBridge.document=null;
  assertEquals("NATIVE_BRIDGE_MISSING",assertThrows(ApiException.class,()->proxies.mutate(actor(),"proxy-one","POST","ABSENT","no-create",config())).code);
  assertEquals(0,nativeBridge.writes);
 }
 @Test void invalidAddressAndUncertainWriteCannotBeReplayed(){
  var invalid=new LinkedHashMap<>(config());invalid.put("serverAddress","http://invalid/path");
  assertThrows(ApiException.class,()->proxies.mutate(actor(),"proxy-one","POST","ABSENT","invalid",invalid));assertEquals(0,nativeBridge.writes);
  nativeBridge.unavailable=true;
  assertThrows(ApiException.class,()->proxies.mutate(actor(),"proxy-one","POST","ABSENT","uncertain",config()));
  assertEquals("NATIVE_WRITE_UNCERTAIN",assertThrows(ApiException.class,()->proxies.mutate(actor(),"proxy-one","POST","ABSENT","uncertain",config())).code);assertEquals(1,nativeBridge.writes);
 }
}
