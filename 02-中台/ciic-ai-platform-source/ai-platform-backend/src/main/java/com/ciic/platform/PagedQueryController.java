package com.ciic.platform;
import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;
@RestController
@RequestMapping("/api/v1")
public class PagedQueryController {
 final PagedQueries queries;
 final CapabilityNativeAdapter gateway;
 PagedQueryController(PagedQueries queries,CapabilityNativeAdapter gateway){this.queries=queries;this.gateway=gateway;}
 Map<String,String> parameters(MultiValueMap<String,String> input){var out=new HashMap<String,String>();input.forEach((key,values)->{if(values.size()!=1)throw queries.invalid();out.put(key,values.getFirst());});return out;}
 ResponseEntity<?> response(Object data){return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",data));}
 @GetMapping("/capabilities/page") ResponseEntity<?> capabilities(Authentication a,@RequestParam MultiValueMap<String,String> q){return response(queries.capabilities(a.getName(),parameters(q)));}
 @GetMapping("/upstreams/page") ResponseEntity<?> upstreams(Authentication a,@RequestParam MultiValueMap<String,String> q){return response(queries.upstreams(a.getName(),parameters(q)));}
 @GetMapping("/upstreams/manage") ResponseEntity<?> upstreamManagement(Authentication a,@RequestParam MultiValueMap<String,String> q){
  var page=queries.upstreams(a.getName(),parameters(q));
  return response(new UpstreamManagement(gateway).view(page));
 }
 @GetMapping("/upstreams/options")
 ResponseEntity<?> upstreamOptions(Authentication a,@RequestParam MultiValueMap<String,String> q){
  var filters=parameters(q);
  if(filters.containsKey("includeRetired")||filters.containsKey("state"))throw queries.invalid();
  queries.active(a.getName());
  return response(queries.upstreams(a.getName(),filters,GatewaySourceRuntime.selectionSources(gateway)));
 }
 @GetMapping("/upstreams/options/{id}")
 ResponseEntity<?> upstreamOption(Authentication a,@PathVariable String id){
  var view=new LinkedHashMap<>(gateway.catalog.upstreamGet(a.getName(),id));
  var binding=GatewaySourceRuntime.binding(gateway.catalog,id);
  if(!binding.isEmpty()){
   var available=GatewaySourceRuntime.selectionSources(gateway);
   if(available!=null){var state=available.state(binding);view.put("associationState",state);
    if(state!=NativeRegistryLink.State.MATCHED)view.put("sourceMissing",true);
   }
  }
  return response(view);
 }
 @GetMapping("/calls/page") ResponseEntity<?> calls(Authentication a,@RequestParam MultiValueMap<String,String> q){return response(queries.calls(a.getName(),parameters(q)));}

 @GetMapping("/reviews/page") ResponseEntity<?> reviews(Authentication a,@RequestParam MultiValueMap<String,String> q){return response(queries.reviews(a.getName(),parameters(q)));}
 @GetMapping("/applications/page") ResponseEntity<?> applications(Authentication a,@RequestParam MultiValueMap<String,String> q){return response(queries.applications(a.getName(),parameters(q)));}
 @GetMapping("/capabilities/{capabilityId}/revisions/page") ResponseEntity<?> revisions(Authentication a,@PathVariable String capabilityId,@RequestParam MultiValueMap<String,String> q){return response(queries.revisions(a.getName(),capabilityId,parameters(q)));}
 @GetMapping("/grants/page") ResponseEntity<?> grants(Authentication a,@RequestParam MultiValueMap<String,String> q){return response(queries.grants(a.getName(),parameters(q)));}
 @GetMapping("/operations/page") ResponseEntity<?> operations(Authentication a,@RequestParam MultiValueMap<String,String> q){return response(queries.operations(a.getName(),parameters(q)));}
 @GetMapping("/capability-operations/page") ResponseEntity<?> capabilityOperations(Authentication a,@RequestParam MultiValueMap<String,String> q){return response(queries.capabilityOperations(a.getName(),parameters(q)));}
}
