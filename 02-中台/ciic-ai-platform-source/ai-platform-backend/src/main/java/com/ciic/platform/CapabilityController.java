package com.ciic.platform;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import static com.ciic.platform.CapabilityModels.*;

@RestController @RequestMapping("/api/v1")
public final class CapabilityController {
 private final CapabilityCatalog catalog;private final ProductResources products;private final NativeCapabilityRequests nativeRequests;private final NativeCapabilityDecisions nativeDecisions;
 @org.springframework.beans.factory.annotation.Value("${platform.native.existing-capability-requests.enabled:false}") boolean nativeRequestsEnabled=false;
 CapabilityController(CapabilityCatalog catalog,ProductResources products,NativeCapabilityRequests nativeRequests,NativeCapabilityDecisions nativeDecisions){this.catalog=catalog;this.products=products;this.nativeRequests=nativeRequests;this.nativeDecisions=nativeDecisions;}
 boolean nativeGrant(String id){return catalog.db.queryForObject("SELECT COUNT(*) FROM capability_grant g JOIN native_capability_business_identity n ON n.capability_id=g.capability_id WHERE g.id=?",Integer.class,id)>0;}
 void requireNativeRequests(){if(!nativeRequestsEnabled)throw new ApiException(503,"NATIVE_REQUESTS_UNAVAILABLE","当前能力的应用申请尚未开放");}
 record Create(String name,Type type,Visibility visibility){}
 record RevisionInput(List<InterfaceInput> interfaces){}
 record ReviewInput(Boolean approved,String reason){}
 record ReleaseInput(String revisionId,Boolean impactAcknowledgement){}
 @GetMapping("/interface-protocols") Map<String,Object> interfaceProtocols(){return Map.of("data",InterfaceContracts.options(
  catalog.protectedReleaseWorkers!=null && catalog.protectedReleaseWorkers.getIfAvailable()!=null));}
 static long version(String value){if(value==null)throw new ApiException(428,"VERSION_REQUIRED","必须提供If-Match");try{long parsed=Long.parseLong(value.replace("\"",""));if(parsed<1)throw new NumberFormatException();return parsed;}catch(NumberFormatException e){throw new ApiException(422,"INVALID_VERSION","版本格式无效");}}
 ResponseEntity<?> data(Object value){return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",value));}
 ResponseEntity<?> created(Object value){return ResponseEntity.status(201).header("Cache-Control","no-store").body(Map.of("data",value));}
 @PostMapping("/capabilities") ResponseEntity<?> create(Authentication a,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody Create input){return created(catalog.create(a.getName(),input.name(),input.type(),input.visibility(),idem));}
 @GetMapping("/capabilities") ResponseEntity<?> list(Authentication a){return data(catalog.list(a.getName()));}
 @GetMapping("/capabilities/{cap}") ResponseEntity<?> get(Authentication a,@PathVariable String cap){
  var view=new LinkedHashMap<>(catalog.get(a.getName(),cap));
  view.put("operationScopesSupported",true);
  return data(view);
 }
 @GetMapping("/capabilities/{cap}/impact") ResponseEntity<?> impact(Authentication a,@PathVariable String cap){return data(catalog.impact(a.getName(),cap));}
 @PostMapping("/upstreams") ResponseEntity<?> upstream(Authentication a,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody UpstreamInput input){return created(catalog.upstream(a.getName(),input,idem));}
 @GetMapping("/upstreams") ResponseEntity<?> upstreams(Authentication a){return data(catalog.upstreamList(a.getName()));}
 @GetMapping("/upstreams/{id}") ResponseEntity<?> upstreamGet(Authentication a,@PathVariable String id){return data(catalog.upstreamGet(a.getName(),id));}
 @GetMapping("/capabilities/{cap}/revisions") ResponseEntity<?> revisions(Authentication a,@PathVariable String cap){return data(catalog.revisions(a.getName(),cap));}
 @GetMapping("/capabilities/{cap}/revisions/{id}") ResponseEntity<?> revision(Authentication a,@PathVariable String cap,@PathVariable String id){return data(catalog.revision(a.getName(),cap,id));}
 @PostMapping("/capabilities/{cap}/revisions") ResponseEntity<?> revisionCreate(Authentication a,@PathVariable String cap,@RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody RevisionInput input){return created(catalog.createRevision(a.getName(),cap,version(version),idem,input.interfaces()));}
 @PutMapping("/capabilities/{cap}/revisions/{id}") ResponseEntity<?> revisionUpdate(Authentication a,@PathVariable String cap,@PathVariable String id,@RequestHeader(value="If-Match",required=false)String version,@RequestBody RevisionInput input){return data(catalog.updateRevision(a.getName(),cap,id,version(version),input.interfaces()));}
 @PostMapping("/capabilities/{cap}/revisions/{id}/validate") ResponseEntity<?> validate(Authentication a,@PathVariable String cap,@PathVariable String id,@RequestHeader(value="If-Match",required=false)String version){return data(catalog.validateRevision(a.getName(),cap,id,version(version)));}
 @PostMapping("/capabilities/{cap}/revisions/{id}/review-requests") ResponseEntity<?> reviewRequest(Authentication a,@PathVariable String cap,@PathVariable String id,@RequestHeader(value="If-Match",required=false)String version){return data(catalog.reviewRequest(a.getName(),cap,id,version(version)));}
 @PostMapping("/capabilities/{cap}/revisions/{id}/review-decisions") ResponseEntity<?> review(Authentication a,@PathVariable String cap,@PathVariable String id,@RequestHeader(value="If-Match",required=false)String version,@RequestBody ReviewInput input){if(input.approved()==null)throw CapabilityModels.invalid("必须明确审核结论");return data(products.review(a.getName(),cap,id,version(version),input.approved(),input.reason()));}
 record ApproveReleaseInput(Boolean impactAcknowledgement){}
 @PostMapping("/capabilities/{cap}/revisions/{id}/approve-and-release")
 ResponseEntity<?> approveAndRelease(Authentication actor,@PathVariable String cap,@PathVariable String id,
   @RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem,
   @RequestBody ApproveReleaseInput input){
  return ResponseEntity.accepted().header("Cache-Control","no-store").body(Map.of("data",
    products.approveAndRelease(actor.getName(),cap,id,version(version),idem,Boolean.TRUE.equals(input.impactAcknowledgement()))));
 }
 @PostMapping("/capabilities/{cap}/release") ResponseEntity<?> release(Authentication a,@PathVariable String cap,@RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody ReleaseInput input){return ResponseEntity.accepted().header("Cache-Control","no-store").body(Map.of("data",catalog.release(a.getName(),cap,input.revisionId(),version(version),idem,Boolean.TRUE.equals(input.impactAcknowledgement()),false)));}
 @PostMapping("/capabilities/{cap}/unpublish") ResponseEntity<?> unpublish(Authentication a,@PathVariable String cap,@RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody ReleaseInput input){return ResponseEntity.accepted().header("Cache-Control","no-store").body(Map.of("data",catalog.release(a.getName(),cap,null,version(version),idem,Boolean.TRUE.equals(input.impactAcknowledgement()),true)));}
 @GetMapping("/capability-operations/{id}") ResponseEntity<?> operation(Authentication a,@PathVariable String id){return data(catalog.operation(a.getName(),id));}
 @PostMapping("/capabilities/{cap}/archive") ResponseEntity<?> archive(Authentication a,@PathVariable String cap,@RequestHeader(value="If-Match",required=false)String version){return data(catalog.archive(a.getName(),cap,version(version)));}
 record UsageInput(String applicationId,List<String> interfaceIds,java.time.Instant validFrom,java.time.Instant expiresAt){}
 @PostMapping("/capabilities/{cap}/usage-requests") ResponseEntity<?> usage(Authentication a,@PathVariable String cap,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody UsageInput input){if(MarketCapabilities.nativeId(cap)){requireNativeRequests();return created(nativeRequests.request(a.getName(),cap,input.applicationId(),input.interfaceIds(),idem,input.validFrom(),input.expiresAt()));}return created(catalog.requestUsage(a.getName(),cap,input.applicationId(),input.interfaceIds(),idem,input.validFrom(),input.expiresAt()));}
 @GetMapping("/grants/{id}") ResponseEntity<?> grant(Authentication a,@PathVariable String id){return data(catalog.grant(a.getName(),id));}
 @PostMapping("/grants/{id}/approve") ResponseEntity<?> approve(Authentication a,@PathVariable String id,@RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem){if(nativeGrant(id)){requireNativeRequests();return ResponseEntity.accepted().body(Map.of("data",nativeDecisions.decision(a.getName(),id,version(version),idem,false)));}return ResponseEntity.accepted().body(Map.of("data",catalog.grantDecision(a.getName(),id,version(version),idem,true,false)));}
 @PostMapping("/grants/{id}/revoke") ResponseEntity<?> revoke(Authentication a,@PathVariable String id,@RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem){if(nativeGrant(id)){requireNativeRequests();return ResponseEntity.accepted().body(Map.of("data",nativeDecisions.decision(a.getName(),id,version(version),idem,true)));}return ResponseEntity.accepted().body(Map.of("data",catalog.grantDecision(a.getName(),id,version(version),idem,false,true)));}
 @PostMapping("/capability-operations/{id}/cancel") ResponseEntity<?> cancel(Authentication a,@PathVariable String id,@RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem){return ResponseEntity.accepted().header("Cache-Control","no-store").body(Map.of("data",catalog.cancel(a.getName(),id,version(version),idem)));}
 record MetadataInput(String name,Visibility visibility){}
 @PatchMapping("/capabilities/{cap}") ResponseEntity<?> metadata(Authentication a,@PathVariable String cap,@RequestHeader(value="If-Match",required=false)String version,@RequestBody MetadataInput input){return data(catalog.updateMetadata(a.getName(),cap,version(version),input.name(),input.visibility()));}
 @GetMapping("/capabilities/{cap}/interfaces") ResponseEntity<?> interfaces(Authentication a,@PathVariable String cap){return data(catalog.publishedInterfaces(a.getName(),cap));}
}
