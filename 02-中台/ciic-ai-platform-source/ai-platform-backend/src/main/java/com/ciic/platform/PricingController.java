package com.ciic.platform;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import static com.ciic.platform.CapabilityController.version;

@RestController
public class PricingController {
 private final UsagePricing pricing;
 PricingController(UsagePricing pricing){this.pricing=pricing;}
 @PostMapping("/api/v1/capabilities/{cap}/price-versions") ResponseEntity<?> create(Authentication actor,@PathVariable String cap,@RequestHeader(value="If-Match",required=false)String expected,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody UsagePricing.PriceInput input){return ResponseEntity.status(201).header("Cache-Control","no-store").body(java.util.Map.of("data",pricing.create(actor.getName(),cap,version(expected),idem,input)));}
 @GetMapping("/api/v1/capabilities/{cap}/price-versions") ResponseEntity<?> prices(Authentication actor,@PathVariable String cap){return ResponseEntity.ok().header("Cache-Control","no-store").body(java.util.Map.of("data",pricing.prices(actor.getName(),cap)));}
 @GetMapping("/api/v1/calls/{call}/costs") ResponseEntity<?> costs(Authentication actor,@PathVariable String call){return ResponseEntity.ok().header("Cache-Control","no-store").body(java.util.Map.of("data",pricing.costs(actor.getName(),call)));}
}
