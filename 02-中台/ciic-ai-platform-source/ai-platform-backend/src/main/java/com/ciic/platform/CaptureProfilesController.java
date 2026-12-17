package com.ciic.platform;
import java.util.*;import java.nio.charset.StandardCharsets;import java.security.MessageDigest;import org.springframework.beans.factory.annotation.Value;import org.springframework.web.bind.annotation.*;import org.springframework.http.ResponseEntity;
@RestController final class CaptureProfilesController {
 final CaptureProfiles profiles;final String token;CaptureProfilesController(CaptureProfiles p,@Value("${platform.collector-token}") String t){profiles=p;token=t;if(t.length()<24)throw new IllegalStateException("Collector credential too short");}
 @GetMapping("/internal/v1/capture-profiles") ResponseEntity<?> get(@RequestHeader(value="X-Collector-Token",required=false) String supplied){if(supplied==null||!MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),supplied.getBytes(StandardCharsets.UTF_8)))throw new ApiException(401,"INVALID_COLLECTOR","采集身份无效");return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",profiles.snapshot()));}
}
