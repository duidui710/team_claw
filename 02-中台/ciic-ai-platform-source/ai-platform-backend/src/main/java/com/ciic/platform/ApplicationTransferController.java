package com.ciic.platform;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
public class ApplicationTransferController {
 private final ApplicationTransfer transfers;
 ApplicationTransferController(ApplicationTransfer transfers){this.transfers=transfers;}
 record TransferInput(String newOwnerId,Boolean impactAcknowledgement){}
 @PostMapping("/api/v1/applications/{id}/transfer") ResponseEntity<?> transfer(Authentication actor,@PathVariable String id,
  @RequestHeader(value="If-Match",required=false)String version,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody TransferInput input){
  return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",transfers.transfer(actor.getName(),id,input.newOwnerId(),CapabilityController.version(version),idem,input.impactAcknowledgement())));
 }
}
