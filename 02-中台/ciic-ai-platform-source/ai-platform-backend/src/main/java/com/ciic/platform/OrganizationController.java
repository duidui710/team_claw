package com.ciic.platform;

import java.util.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.Authentication;
import org.springframework.http.ResponseEntity;
import static com.ciic.platform.CapabilityModels.*;

@RestController
public final class OrganizationController {
 final OrganizationDirectory directory;final CapabilityVisibility visibility;
 OrganizationController(OrganizationDirectory directory,CapabilityVisibility visibility){this.directory=directory;this.visibility=visibility;}
 @GetMapping("/api/v1/organizations") ResponseEntity<?> list(Authentication actor){return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",directory.read(actor.getName())));}
 record VisibilityInput(Visibility visibility,List<String> organizationIds){}
 @PutMapping("/api/v1/capabilities/{cap}/visibility") ResponseEntity<?> set(Authentication actor,@PathVariable String cap,@RequestHeader(value="If-Match",required=false)String version,@RequestBody VisibilityInput input){return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",visibility.set(actor.getName(),cap,CapabilityController.version(version),input.visibility(),input.organizationIds())));}
}
