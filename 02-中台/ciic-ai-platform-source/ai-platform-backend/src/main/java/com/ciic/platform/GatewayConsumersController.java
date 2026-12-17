package com.ciic.platform;
import java.util.*;import org.springframework.http.ResponseEntity;import org.springframework.security.core.Authentication;import org.springframework.web.bind.annotation.*;
@RestController @RequestMapping("/api/v1/platform/gateway/consumers") final class GatewayConsumersController {
 final ConsoleConsumers consumers;GatewayConsumersController(ConsoleConsumers consumers){this.consumers=consumers;}
 record Configuration(Map<String,Object> configuration){}
 ResponseEntity<?> data(Object value){return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",value));}
 static String version(String supplied){if(supplied==null)throw new ApiException(428,"VERSION_REQUIRED","必须携带配置版本");return supplied;}
 @GetMapping ResponseEntity<?> list(Authentication actor){return data(consumers.list(actor.getName()));}
 @GetMapping("/{consumer}/configuration") ResponseEntity<?> read(Authentication actor,@PathVariable String consumer){return data(consumers.read(actor.getName(),consumer));}
 @PostMapping ResponseEntity<?> create(Authentication actor,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody Configuration input){return data(consumers.create(actor.getName(),idem,input.configuration()));}
 @PutMapping("/{consumer}/configuration") ResponseEntity<?> write(Authentication actor,@PathVariable String consumer,@RequestHeader(value="If-Match",required=false)String expected,@RequestHeader(value="Idempotency-Key",required=false)String idem,@RequestBody Configuration input){return data(consumers.update(actor.getName(),consumer,version(expected),idem,input.configuration()));}
 @DeleteMapping("/{consumer}/configuration") ResponseEntity<?> delete(Authentication actor,@PathVariable String consumer,@RequestHeader(value="If-Match",required=false)String expected,@RequestHeader(value="Idempotency-Key",required=false)String idem){return data(consumers.delete(actor.getName(),consumer,version(expected),idem));}
}
