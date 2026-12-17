package com.ciic.platform;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import static com.ciic.platform.CapabilityController.version;
@RestController @RequestMapping("/api/v1")
public class ProductController {
 private final ProductResources resources;ProductController(ProductResources resources){this.resources=resources;}
 @GetMapping("/upstreams/{id}/versions") ResponseEntity<?> versions(Authentication a,@PathVariable String id){return response(resources.upstreamVersions(a.getName(),id));}
 @GetMapping("/upstreams/{id}/impact") ResponseEntity<?> impact(Authentication a,@PathVariable String id){return response(resources.impact(a.getName(),id));}
 @PostMapping("/upstreams/{id}/versions") ResponseEntity<?> versionCreate(Authentication a,@PathVariable String id,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody CapabilityModels.UpstreamInput input){return response(resources.createVersion(a.getName(),id,idem,input));}
 record ServiceKey(String credential){}
 @PutMapping("/upstreams/{id}/service-key")
 ResponseEntity<?> serviceKey(Authentication a,@PathVariable String id,@RequestHeader("If-Match")String expected,
  @RequestHeader("Idempotency-Key")String idem,@RequestBody ServiceKey input){
  return response(resources.updateServiceKey(a.getName(),id,version(expected),idem,input.credential()));
 }
 @PostMapping("/upstreams/{id}/archive")
 ResponseEntity<?> archiveUpstream(Authentication a,@PathVariable String id,@RequestHeader("If-Match")String expected,
  @RequestHeader("Idempotency-Key")String idem){
  return response(resources.setUpstreamArchive(a.getName(),id,version(expected),idem,true));
 }
 @PostMapping("/upstreams/{id}/restore")
 ResponseEntity<?> restoreUpstream(Authentication a,@PathVariable String id,@RequestHeader("If-Match")String expected,
  @RequestHeader("Idempotency-Key")String idem){
  return response(resources.setUpstreamArchive(a.getName(),id,version(expected),idem,false));
 }
 record Reason(String reason){}
 @PostMapping("/grants/{id}/reject") ResponseEntity<?> reject(Authentication a,@PathVariable String id,@RequestHeader(value="If-Match",required=false)String expected,@RequestBody Reason reason){return response(resources.rejectUsage(a.getName(),id,version(expected),reason.reason()));}
 private ResponseEntity<?> response(Object data){return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",data));}
}
