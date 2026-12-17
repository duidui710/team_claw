package com.ciic.platform;
import java.util.Map;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
@RestController
public class CredentialReadController {
    private final CredentialReads reads;
    CredentialReadController(CredentialReads reads){this.reads=reads;}
    @PostMapping("/api/v1/applications/{app}/credential-receipts")
    ResponseEntity<?> issue(Authentication auth,@PathVariable String app){return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(Map.of("data",reads.issue(auth.getName(),app)));}
    @PostMapping("/api/v1/credential-receipts/{id}/consume")
    ResponseEntity<?> consume(Authentication auth,@PathVariable String id){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("data",reads.consume(auth.getName(),id)));}
}
