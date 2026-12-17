package com.ciic.platform;
import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;
@RestController
public class CallTrendsController {
 private final CallTrends trends;CallTrendsController(CallTrends trends){this.trends=trends;}
 @GetMapping("/api/v1/observability/calls/trends") ResponseEntity<?> trends(Authentication auth,@RequestParam MultiValueMap<String,String> query){var q=new HashMap<String,String>();query.forEach((k,v)->{if(v.size()!=1)throw CallTrends.invalid();q.put(k,v.getFirst());});return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",trends.query(auth.getName(),q)));}
}
