package com.ciic.platform;
import java.util.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
@RestController @RequestMapping("/api/v1")
public class ApplicationController {
 private final ApplicationService service; ApplicationController(ApplicationService service){this.service=service;}
 record CreateApplication(@NotBlank @Size(max=100) String name){}
 record CredentialRequest(@Size(max=256) String customKey,@Min(1) @Max(604800) Integer handoverSeconds){}
 @PostMapping("/applications") ResponseEntity<?> create(Authentication auth,@Valid @RequestBody CreateApplication request){return ResponseEntity.status(201).body(Map.of("data",service.create(auth.getName(),request.name)));}
 @GetMapping("/applications") Map<String,Object> list(Authentication auth){return Map.of("data",service.list(auth.getName()));}
 @GetMapping("/applications/{id}") Map<String,Object> get(Authentication auth,@PathVariable String id){return Map.of("data",service.get(auth.getName(),id));}
 @PostMapping("/applications/{id}/credentials") ResponseEntity<?> credential(Authentication auth,@PathVariable String id,@RequestHeader(value="If-Match",required=false) String version,@RequestHeader(value="Idempotency-Key",required=false) String idem,@Valid @RequestBody CredentialRequest request){
  if(version==null)throw new ApiException(428,"VERSION_REQUIRED","必须提供If-Match");long expected;try{expected=Long.parseLong(version.replace("\"",""));}catch(NumberFormatException e){throw new ApiException(422,"INVALID_VERSION","版本格式不正确");}
  return ResponseEntity.accepted().body(Map.of("data",service.reserveCredential(auth.getName(),id,expected,idem,request.customKey,request.handoverSeconds)));
 }
 @GetMapping("/operations/{id}") Map<String,Object> operation(Authentication auth,@PathVariable String id){return Map.of("data",service.operation(auth.getName(),id));}
}
