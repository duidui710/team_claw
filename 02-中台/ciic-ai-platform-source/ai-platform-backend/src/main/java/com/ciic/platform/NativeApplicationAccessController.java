package com.ciic.platform;

import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/api/v1/applications/{app}/administrator-access")
final class NativeApplicationAccessController {
 final NativeApplicationAccess access;
 NativeApplicationAccessController(NativeApplicationAccess access){this.access=access;}
 @GetMapping("/page") ResponseEntity<?> page(Authentication actor,@PathVariable String app,@RequestParam MultiValueMap<String,String> input){
  var values=new LinkedHashMap<String,String>();input.forEach((key,list)->{if(list.size()!=1)throw access.pages.invalid();values.put(key,list.getFirst());});
  return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",access.page(actor.getName(),app,values)));
 }
}
