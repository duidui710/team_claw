package com.ciic.platform;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
@RestController
public class GatewayStatusController {
    private final HigressManagementProbe probe;
    private final ResourceAccess access;
    GatewayStatusController(HigressManagementProbe probe,ResourceAccess access) { this.probe = probe; this.access=access; }
    @GetMapping("/api/v1/gateway/status")
    Map<String,Object> status(Authentication auth) {
        if (!access.isAdmin(auth.getName()))
            throw new ApiException(403,"FORBIDDEN","需要平台运维权限");
        return Map.of("data",probe.status());
    }
}
