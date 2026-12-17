package com.ciic.platform;
import java.util.Map;import org.springframework.http.ResponseEntity;import org.springframework.security.core.Authentication;import org.springframework.web.bind.annotation.*;
@RestController @RequestMapping("/api/v1/gateway-capabilities") final class GatewayCatalogController {
 final GatewayCatalog catalog;GatewayCatalogController(GatewayCatalog catalog){this.catalog=catalog;}
 ResponseEntity<?> data(Object d){return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",d));}
 @GetMapping ResponseEntity<?> list(Authentication a){return data(catalog.list(a.getName()));}
 @GetMapping("/{id}") ResponseEntity<?> get(Authentication a,@PathVariable String id){return data(catalog.get(a.getName(),id));}
 @PostMapping ResponseEntity<?> register(Authentication a,@RequestBody GatewayCatalog.Registration input){return data(catalog.register(a.getName(),input));}
}
