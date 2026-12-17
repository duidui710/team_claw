package com.ciic.platform;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
@RestController
public class CallController {
 private final CallRecordService service;private final CallContents contents;private final String token;private final PublicationCaptureCheck publicationCapture;
 CallController(CallRecordService service,CallContents contents,CapabilityCatalog catalog,@Value("${platform.collector-token}") String token){this.service=service;this.contents=contents;this.token=token;this.publicationCapture=new PublicationCaptureCheck(catalog.db);if(token.length()<24)throw new IllegalStateException("Collector credential too short");}
 public record Event(@NotBlank @Size(max=64) String eventId,@NotBlank @Size(max=64) String callId,@NotBlank @Size(max=16) String type,@Size(max=64) String applicationId,@Size(max=64) String capabilityId,@Size(max=64) String interfaceId,@NotBlank @Size(max=16) String source,@Size(max=64) String userId,@Size(max=128) String sessionId,@Size(max=128) String externalRequestId,@NotBlank @Size(max=40) String startedAt,@Size(max=32) String status,Integer httpStatus,Map<String,Object> usage,Map<String,Object> metadata,Map<String,Object> body,@Size(max=32) String captureState,Integer schemaVersion,CallContents.Part part,List<CallContents.Manifest> partManifest,@Size(max=32) String contentPolicy){}
 @PostMapping("/internal/v1/call-events") Map<String,Object> ingest(@RequestHeader(value="X-Collector-Token",required=false) String supplied,@Valid @RequestBody Event event){
  if(supplied==null||!MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),supplied.getBytes(StandardCharsets.UTF_8)))throw new ApiException(401,"INVALID_COLLECTOR","采集身份无效");
  if(PublicationCaptureCheck.USER.equals(event.userId())){
   publicationCapture.receive(event);
   return Map.of("data",Map.of("persisted",true,"verification",true));
  }
  // This identity originates only in a backend-signed trial Key check.
  if("TRIAL".equals(event.source())&&event.applicationId()==null&&TrialUpstreamKeyCheck.PROBE_USER.equals(event.userId()))
   return Map.of("data",Map.of("persisted",true,"verification",true));
  return Map.of("data",service.ingest(event));
 }
 @GetMapping("/api/v1/calls") Map<String,Object> list(Authentication auth){return Map.of("data",service.list(auth.getName()));}
 @GetMapping("/api/v1/calls/{id}") Map<String,Object> detail(Authentication auth,@PathVariable String id){return Map.of("data",service.detail(auth.getName(),id));}
 @GetMapping("/api/v1/calls/{id}/body") org.springframework.http.ResponseEntity<?> body(Authentication auth,@PathVariable String id){return privateResponse(service.body(auth.getName(),id));}
 @GetMapping("/api/v1/calls/{id}/contents/{content}") org.springframework.http.ResponseEntity<?> content(Authentication auth,@PathVariable String id,@PathVariable String content){return privateResponse(contents.describe(auth.getName(),id,content));}
 @GetMapping("/api/v1/calls/{id}/contents/{content}/chunks/{sequence}") org.springframework.http.ResponseEntity<?> chunk(Authentication auth,@PathVariable String id,@PathVariable String content,@PathVariable int sequence){return privateResponse(contents.chunk(auth.getName(),id,content,sequence));}
 @GetMapping("/api/v1/calls/{id}/contents/{content}/chunks") org.springframework.http.ResponseEntity<?> chunks(Authentication auth,
     @PathVariable String id,@PathVariable String content,@RequestParam int start,@RequestParam(defaultValue="64") int limit){
  return privateResponse(contents.chunks(auth.getName(),id,content,start,limit));
 }
 private org.springframework.http.ResponseEntity<?> privateResponse(Object data){return org.springframework.http.ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(Map.of("data",data));}
}
