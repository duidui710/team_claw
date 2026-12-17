package com.ciic.platform;

import java.util.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** CAS-aware fixture for tests of the market proxy API. */
final class ProxyBridgeFixture {
 final NativeGatewayConnection connection = new NativeGatewayConnection(
     NativeGatewayConnection.review("http://127.0.0.1:18874", "http://127.0.0.1:18322"));
 final CapabilityNativeAdapter api = spy(new CapabilityNativeAdapter(null,new NativeCaptureConfiguration(false,""),connection));
 Map<String,Object> document = new LinkedHashMap<>(Map.of("apiVersion","networking.higress.io/v1","kind","McpBridge",
     "metadata",new LinkedHashMap<>(Map.of("name","default","namespace",connection.namespace,"uid","bridge-uid","resourceVersion","1")),
     "spec",new LinkedHashMap<>(Map.of("registries",List.of(), "proxies",List.of()))));
 int writes;
 boolean unavailable;
 Runnable beforeWrite = () -> {};

 ProxyBridgeFixture() {
  doAnswer(call -> document == null ? null : api.copy(document)).when(api).request(eq(connection.bridge()),eq("GET"),isNull());
  doAnswer(call -> {
   writes++;
   if (unavailable) throw new ApiException(503,"NATIVE_UNAVAILABLE","fixture unavailable");
   beforeWrite.run();
   Map<String,Object> candidate=call.getArgument(2);
   var meta=GatewayInventory.map(candidate.get("metadata"));
   if (document == null || !Objects.equals(meta.get("uid"), metadata().get("uid")) ||
       !Objects.equals(meta.get("resourceVersion"),metadata().get("resourceVersion"))) {
    throw new ApiException(409,"NATIVE_VERSION_CONFLICT","fixture conflict");
   }
   document=api.copy(candidate); bump();
   return api.copy(document);
  }).when(api).request(eq(connection.bridge()),eq("PUT"),any());
 }

 void bump() { metadata().put("resourceVersion", ""+(Integer.parseInt(metadata().get("resourceVersion").toString())+1)); }
 Map<String,Object> metadata() {return rawMap(document.get("metadata"));}
 Map<String,Object> spec() {return rawMap(document.get("spec"));}
 @SuppressWarnings("unchecked") private static Map<String,Object> rawMap(Object raw) {return (Map<String,Object>)raw;}
 @SuppressWarnings("unchecked") List<Map<String,Object>> proxies() {return (List<Map<String,Object>>)spec().get("proxies");}
 void proxies(Map<String,Object>... values) {spec().put("proxies", new ArrayList<>(Arrays.asList(values))); bump();}
 GatewayConsoleOperations market(GatewayConsoleOperations original) {
  return new GatewayConsoleOperations(original.nativeApi,original.inventory,original.catalog,original.hashing,api);
 }
}
