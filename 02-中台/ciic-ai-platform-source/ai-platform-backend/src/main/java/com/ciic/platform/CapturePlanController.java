package com.ciic.platform;

import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** Stable business contract; native plugin names and deployment secrets stay in the adapter. */
@RestController
public final class CapturePlanController {
    private final CapturePlans plans;
    private final ResourceAccess access;
    private final CapturePlanStore store;
    private final CapturePlanExecution execution;
    CapturePlanController(CapturePlans plans, ResourceAccess access, CapturePlanStore store,CapturePlanExecution execution) { this.plans = plans; this.access = access; this.store=store;this.execution=execution; }
    public record Request(List<CapturePlans.Binding> routes) {}

    @PostMapping("/api/v1/gateway/capture-plans/preview")
    ResponseEntity<?> preview(Authentication auth, @RequestBody Request request) {
        if (!access.isAdmin(auth.getName())) throw new ApiException(403, "FORBIDDEN", "需要平台运维权限");
        return ResponseEntity.ok().header("Cache-Control", "no-store")
            .body(Map.of("data", plans.preview(request.routes())));
    }

    @PostMapping("/api/v1/gateway/capture-plans")
    ResponseEntity<?> freeze(Authentication auth, @RequestHeader(value="Idempotency-Key", required=false) String idem,
                             @RequestBody Request request) {
        if (!access.isAdmin(auth.getName())) throw new ApiException(403, "FORBIDDEN", "需要平台运维权限");
        return ResponseEntity.status(201).header("Cache-Control", "no-store")
            .body(Map.of("data",store.freeze(auth.getName(),idem,request.routes())));
    }

    @GetMapping("/api/v1/gateway/capture-plans/{id}")
    ResponseEntity<?> get(Authentication auth, @PathVariable String id) {
        if (!access.isAdmin(auth.getName())) throw new ApiException(403, "FORBIDDEN", "需要平台运维权限");
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(Map.of("data",store.get(id)));
    }
    @PostMapping("/api/v1/gateway/capture-plans/{id}/preflight")
    ResponseEntity<?> preflight(Authentication auth,@PathVariable String id,@RequestHeader(value="If-Match",required=false) String version) {
        requireAdmin(auth);return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",execution.preflight(id,version(version))));
    }
    @PostMapping("/api/v1/gateway/capture-plans/{id}/apply-review")
    ResponseEntity<?> apply(Authentication auth,@PathVariable String id,@RequestHeader(value="If-Match",required=false) String version) {
        requireAdmin(auth);return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",execution.apply(auth.getName(),id,version(version))));
    }
    private void requireAdmin(Authentication auth){if(!access.isAdmin(auth.getName()))throw new ApiException(403,"FORBIDDEN","需要平台运维权限");}
    private long version(String value){if(value==null)throw new ApiException(428,"VERSION_REQUIRED","必须提供If-Match");try{return Long.parseLong(value.replace("\"",""));}catch(NumberFormatException e){throw new ApiException(422,"INVALID_VERSION","操作版本格式无效");}}
}
