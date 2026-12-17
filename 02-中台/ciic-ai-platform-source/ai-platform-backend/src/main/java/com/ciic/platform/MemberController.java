package com.ciic.platform;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
@RestController
@RequestMapping("/api/v1/applications/{app}/members")
public class MemberController {
    private final ApplicationMembers members;
    MemberController(ApplicationMembers members){this.members=members;}
    @GetMapping Map<String,Object> list(Authentication auth,@PathVariable String app){return Map.of("data",members.list(auth.getName(),app));}
    record AddMember(@NotBlank @Size(max=64) String username) {}
    @PostMapping ResponseEntity<?> addByUsername(Authentication auth,@PathVariable String app,@Valid @RequestBody AddMember body,
            @RequestHeader(value="If-Match",required=false) String version){
        members.addByUsername(auth.getName(),app,body.username(),version(version));
        return ResponseEntity.noContent().build();
    }
    @PutMapping("/{user}") ResponseEntity<?> add(Authentication auth,@PathVariable String app,@PathVariable String user,@RequestHeader(value="If-Match",required=false) String version){members.set(auth.getName(),app,user,version(version),true);return ResponseEntity.noContent().build();}
    @DeleteMapping("/{user}") ResponseEntity<?> remove(Authentication auth,@PathVariable String app,@PathVariable String user,@RequestHeader(value="If-Match",required=false) String version){members.set(auth.getName(),app,user,version(version),false);return ResponseEntity.noContent().build();}
    private long version(String value){if(value==null)throw new ApiException(428,"VERSION_REQUIRED","必须提供If-Match");try{return Long.parseLong(value.replace("\"",""));}catch(NumberFormatException e){throw new ApiException(422,"INVALID_VERSION","版本格式不正确");}}
}
