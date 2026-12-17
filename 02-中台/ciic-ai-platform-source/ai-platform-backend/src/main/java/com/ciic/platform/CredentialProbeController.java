package com.ciic.platform;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
@RestController
final class CredentialProbeController {
 @PostMapping("/internal/v1/credential-probe") ResponseEntity<?> probe(){return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("status","ok"));}
}
