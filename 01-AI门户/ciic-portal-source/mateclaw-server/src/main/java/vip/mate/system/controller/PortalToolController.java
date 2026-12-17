package vip.mate.system.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import vip.mate.auth.service.AuthService;
import vip.mate.common.result.R;
import vip.mate.exception.MateClawException;
import vip.mate.system.model.PortalTool;
import vip.mate.system.model.PortalToolConfiguration;
import vip.mate.system.service.PortalToolService;
import vip.mate.workspace.core.annotation.RequireGlobalAdmin;

import java.util.List;

@RestController
@RequestMapping("/api/v1/settings/portal-tools")
@RequiredArgsConstructor
public class PortalToolController {
    private final PortalToolService service;
    private final AuthService authService;

    @GetMapping
    public R<PortalToolConfiguration> get(Authentication auth) {
        return R.ok(service.getConfiguration(userId(auth)));
    }

    @PutMapping
    @RequireGlobalAdmin
    public R<List<PortalTool>> saveTools(@RequestBody List<PortalTool> tools) {
        return R.ok(service.saveTools(tools));
    }

    @PutMapping("/selection")
    public R<List<String>> saveSelection(@RequestBody List<String> ids, Authentication auth) {
        return R.ok(service.saveSelection(userId(auth), ids));
    }

    private Long userId(Authentication auth) {
        if (auth == null || auth.getName() == null) throw new MateClawException(401, "Authentication required");
        var user = authService.findByUsername(auth.getName());
        if (user == null || user.getId() == null) throw new MateClawException(401, "Authentication required");
        return user.getId();
    }
}
