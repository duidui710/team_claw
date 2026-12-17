package com.ciic.platform;
import org.springframework.web.bind.annotation.*;import org.springframework.security.core.Authentication;import org.springframework.http.ResponseEntity;
@RestController
class TokenQuotaController {
 final TokenQuotas quotas;TokenQuotaController(TokenQuotas q){quotas=q;}
 @PostMapping("/api/v1/applications/{app}/interfaces/{iface}/token-quota-adjustments")ResponseEntity<?> adjust(Authentication actor,@PathVariable String app,@PathVariable String iface,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody TokenQuotas.Adjustment input){return ResponseEntity.accepted().header("Cache-Control","no-store").body(java.util.Map.of("data",quotas.adjust(actor.getName(),app,iface,idem,input)));}
 @GetMapping("/api/v1/applications/{app}/interfaces/{iface}/token-quota")ResponseEntity<?> read(Authentication actor,@PathVariable String app,@PathVariable String iface){return ResponseEntity.ok().header("Cache-Control","no-store").body(java.util.Map.of("data",quotas.read(actor.getName(),app,iface)));}
}
