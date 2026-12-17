package com.ciic.platform;

import java.util.Map;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.Authentication;
import org.springframework.http.ResponseEntity;

@RestController
public final class TrialController {
    final TrialPermissions trials;
    TrialController(TrialPermissions trials){this.trials=trials;}
    private ResponseEntity<?> result(int status,Object data){return ResponseEntity.status(status).header("Cache-Control","no-store").body(Map.of("data",data));}
    @GetMapping("/api/v1/capabilities/{cap}/interfaces/{iface}/trial-policy")
    ResponseEntity<?> policy(Authentication actor,@PathVariable String cap,@PathVariable String iface){return result(200,trials.policy(actor.getName(),cap,iface));}
    @PutMapping("/api/v1/capabilities/{cap}/interfaces/{iface}/trial-policy")
    ResponseEntity<?> configure(Authentication actor,@PathVariable String cap,@PathVariable String iface,@RequestHeader(value="If-Match",required=false)String version,@RequestBody TrialPermissions.PolicyInput input){return result(200,trials.configure(actor.getName(),cap,iface,CapabilityController.version(version),input));}
    record IssueInput(String capabilityId,String interfaceId){}
    @PostMapping("/api/v1/trial-permissions")
    ResponseEntity<?> issue(Authentication actor,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody IssueInput input){return result(201,trials.issue(actor.getName(),input.capabilityId(),input.interfaceId(),idem));}
    @GetMapping("/api/v1/trial-permissions/{id}")
    ResponseEntity<?> get(Authentication actor,@PathVariable String id){return result(200,trials.get(actor.getName(),id));}
    @DeleteMapping("/api/v1/trial-permissions/{id}")
    ResponseEntity<?> revoke(Authentication actor,@PathVariable String id){return result(200,trials.revoke(actor.getName(),id));}
}
