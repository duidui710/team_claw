package com.ciic.platform;
import java.util.Map;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.Authentication;
import org.springframework.http.ResponseEntity;
@RestController
public final class TrialGatewayController {
 final TrialGatewayConfiguration gateway;
 TrialGatewayController(TrialGatewayConfiguration gateway){this.gateway=gateway;}
 private ResponseEntity<?> result(int code,Object data){return ResponseEntity.status(code).header("Cache-Control","no-store").body(Map.of("data",data));}
 @GetMapping("/api/v1/capabilities/{cap}/interfaces/{iface}/trial-gateway")
 ResponseEntity<?> current(Authentication actor,@PathVariable String cap,@PathVariable String iface){return result(200,gateway.current(actor.getName(),cap,iface));}
 @PutMapping("/api/v1/capabilities/{cap}/interfaces/{iface}/trial-gateway")
 ResponseEntity<?> configure(Authentication actor,@PathVariable String cap,@PathVariable String iface,@RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody TrialGatewayConfiguration.Input input){return result(201,gateway.configure(actor.getName(),cap,iface,CapabilityController.version(version),idem,input));}
 @GetMapping("/api/v1/capabilities/{cap}/interfaces/{iface}/trial-gateway-revisions/{revision}")
 ResponseEntity<?> revision(Authentication actor,@PathVariable String cap,@PathVariable String iface,@PathVariable String revision){return result(200,gateway.revision(actor.getName(),cap,iface,revision));}
 @PutMapping("/api/v1/capabilities/{cap}/interfaces/{iface}/trial-gateway-revisions/{revision}/key-check")
 ResponseEntity<?> keyCheck(Authentication actor,@PathVariable String cap,@PathVariable String iface,@PathVariable String revision,@RequestBody CapabilityModels.Probe probe){
  return result(200,gateway.configureKeyCheck(actor.getName(),cap,iface,revision,probe));
 }
 @PostMapping("/api/v1/capabilities/{cap}/interfaces/{iface}/trial-gateway-revisions/{revision}/prepare")
 ResponseEntity<?> prepare(Authentication actor,@PathVariable String cap,@PathVariable String iface,@PathVariable String revision,@RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem){return result(202,gateway.prepare(actor.getName(),cap,iface,revision,CapabilityController.version(version),idem));}
}
