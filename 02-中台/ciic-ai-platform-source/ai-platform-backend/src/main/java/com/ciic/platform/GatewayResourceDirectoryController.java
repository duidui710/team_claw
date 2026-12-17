package com.ciic.platform;
import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/api/v1/platform/gateway/directory")
final class GatewayResourceDirectoryController {
 final GatewayResourceDirectory directory;
 GatewayResourceDirectoryController(GatewayResourceDirectory directory){this.directory=directory;}
 ResponseEntity<?> data(Object value){return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",value));}
 @GetMapping("/sources") ResponseEntity<?> sources(Authentication actor,@RequestParam(defaultValue="all") String view){
  if(!Set.of("all","business").contains(view))throw CapabilityModels.invalid("服务目录视图无效");
  return data(directory.sources(actor.getName(),"business".equals(view)));
 }
 @GetMapping("/routes") ResponseEntity<?> routes(Authentication actor,@RequestParam(defaultValue="ALL") String type){return data(directory.routes(actor.getName(),type));}
 @GetMapping("/discovered-services") ResponseEntity<?> discovered(Authentication actor,@RequestParam(required=false) String source){return data(directory.discovered(actor.getName(),source));}
 record Registration(String name,CapabilityModels.AuthMode authMode,String credential,String sourceVersion){}
 record DiscoveredRegistration(String service,int port,String name,CapabilityModels.AuthMode authMode,String credential,String source,String sourceVersion){}
 @PostMapping("/sources/{source}/registration") ResponseEntity<?> register(Authentication actor,@PathVariable String source,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody Registration input){return data(directory.register(actor.getName(),source,idem,input.name(),input.authMode(),input.credential(),input.sourceVersion()));}
 record Confirmation(String sourceVersion){}
 @PostMapping("/sources/{source}/registrations/{upstream}/confirmation") ResponseEntity<?> confirm(Authentication actor,@PathVariable String source,@PathVariable String upstream,@RequestBody Confirmation input){
  return data(directory.confirm(actor.getName(),source,upstream,input.sourceVersion()));
 }
 @PostMapping("/discovered-services/registration") ResponseEntity<?> registerDiscovered(Authentication actor,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody DiscoveredRegistration input){
  return data(directory.registerDiscovered(actor.getName(),input.source(),input.service(),input.port(),idem,input.name(),input.authMode(),input.credential(),input.sourceVersion()));
 }
}
