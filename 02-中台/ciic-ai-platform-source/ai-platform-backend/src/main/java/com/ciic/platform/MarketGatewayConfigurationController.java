package com.ciic.platform;

import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** Market-owned endpoints; the official Console never calls or passes through these. */
@RestController
final class MarketGatewayConfigurationController {
 private final GatewayConsoleOperations operations;
 private final ConsoleServiceSources sources;
 private final ConsoleProxyServers proxies;

 MarketGatewayConfigurationController(GatewayConsoleOperations operations, ConsoleServiceSources sources, ConsoleProxyServers proxies) {
  this.operations=operations;
  this.sources=sources;
  this.proxies=proxies;
 }
 @GetMapping("/api/v1/platform/gateway/routes/{route}/configuration") ResponseEntity<?> read(Authentication actor,@PathVariable String route){return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",operations.route(actor.getName(),route)));}
 record Configuration(Map<String,Object> configuration){}
 record SourceCreation(Map<String,Object> configuration,String displayName,ConsoleServiceSources.Access access){}
 @PutMapping("/api/v1/platform/gateway/routes/{route}/configuration") ResponseEntity<?> write(Authentication actor,@PathVariable String route,@RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody Configuration input){if(version==null)throw new ApiException(428,"VERSION_REQUIRED","必须携带配置版本");return ResponseEntity.accepted().header("Cache-Control","no-store").body(Map.of("data",configureNativeRoute(actor.getName(),route,version,idem,input.configuration())));}
 Map<String,Object> configureNativeRoute(String actor,String route,String version,String idem,Map<String,Object> config){ConsolePublishedRoutes.requireNativeEdit(operations,route);return operations.configure(actor,route,version,idem,config);}
 @GetMapping("/api/v1/platform/gateway/service-sources/{source}/configuration") ResponseEntity<?> source(Authentication actor,@PathVariable String source){return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",sources.read(actor.getName(),source)));}
 @GetMapping("/api/v1/platform/gateway/service-source-proxies") ResponseEntity<?> sourceProxies(Authentication actor){return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",sources.proxyNames(actor.getName())));}
 @GetMapping("/api/v1/platform/gateway/proxy-servers") ResponseEntity<?> proxyServers(Authentication actor){return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",proxies.list(actor.getName())));}
 @PostMapping("/api/v1/platform/gateway/proxy-servers") ResponseEntity<?> createProxy(Authentication actor,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody Configuration input){String name=Objects.toString(input.configuration().get("name"),"");return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",proxies.mutate(actor.getName(),name,"POST","ABSENT",idem,input.configuration())));}
 @PutMapping("/api/v1/platform/gateway/proxy-servers/{name}") ResponseEntity<?> updateProxy(Authentication actor,@PathVariable String name,@RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody Configuration input){if(version==null)throw new ApiException(428,"VERSION_REQUIRED","必须携带配置版本");return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",proxies.mutate(actor.getName(),name,"PUT",version,idem,input.configuration())));}
 @DeleteMapping("/api/v1/platform/gateway/proxy-servers/{name}") ResponseEntity<?> deleteProxy(Authentication actor,@PathVariable String name,@RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem){if(version==null)throw new ApiException(428,"VERSION_REQUIRED","必须携带配置版本");return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",proxies.mutate(actor.getName(),name,"DELETE",version,idem,null)));}
 @PutMapping("/api/v1/platform/gateway/service-sources/{source}/configuration") ResponseEntity<?> configureSource(Authentication actor,@PathVariable String source,@RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody Configuration input){if(version==null)throw new ApiException(428,"VERSION_REQUIRED","必须携带配置版本");return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",sources.update(actor.getName(),source,version,idem,input.configuration())));}

 @PostMapping("/api/v1/platform/gateway/service-sources") ResponseEntity<?> createSource(Authentication actor,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody SourceCreation input){return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",sources.create(actor.getName(),idem,input.configuration(),input.displayName(),input.access())));}
 @DeleteMapping("/api/v1/platform/gateway/service-sources/{source}/configuration") ResponseEntity<?> deleteSource(Authentication actor,@PathVariable String source,@RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem){if(version==null)throw new ApiException(428,"VERSION_REQUIRED","必须携带配置版本");return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",sources.delete(actor.getName(),source,version,idem)));}

}
