package com.ciic.platform;

import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/market/capabilities")
final class MarketCapabilitiesController {
 final MarketCapabilities market;
 MarketCapabilitiesController(MarketCapabilities market){this.market=market;}
 ResponseEntity<?> data(Object value){return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",value));}
 @GetMapping("/page") ResponseEntity<?> page(Authentication actor,@RequestParam MultiValueMap<String,String> query){
  var input=new LinkedHashMap<String,String>();query.forEach((key,values)->{if(values.size()!=1)throw market.pages.invalid();input.put(key,values.getFirst());});
  return data(market.page(actor.getName(),input));
 }
 @GetMapping("/{id}") ResponseEntity<?> get(Authentication actor,@PathVariable String id){return data(market.get(actor.getName(),id));}
 @GetMapping("/{id}/interfaces") ResponseEntity<?> interfaces(Authentication actor,@PathVariable String id){return data(market.interfaces(actor.getName(),id));}
}
