package com.ciic.platform;

import java.time.Instant;
import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;

@RestController
public class ObservationController {
 private final CallObservation service;
 ObservationController(CallObservation service){this.service=service;}
 @GetMapping("/api/v1/observability/calls/summary") ResponseEntity<?> summary(Authentication actor,@RequestParam MultiValueMap<String,String> query){
  for(var entry:query.entrySet())if(!Set.of("applicationId","startedFrom","startedBefore").contains(entry.getKey())||entry.getValue().size()!=1||entry.getValue().getFirst().isBlank())throw CallObservation.invalid();
  Instant from=null,before=null;
  try{if(query.containsKey("startedFrom"))from=Instant.parse(query.getFirst("startedFrom"));if(query.containsKey("startedBefore"))before=Instant.parse(query.getFirst("startedBefore"));}catch(RuntimeException e){throw CallObservation.invalid();}
  return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",service.summary(actor.getName(),query.getFirst("applicationId"),from,before)));
 }
}
