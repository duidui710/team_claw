package vip.mate.system.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import vip.mate.common.result.R;
import vip.mate.system.model.PortalLink;
import vip.mate.system.service.PortalLinkService;
import vip.mate.workspace.core.annotation.RequireGlobalAdmin;
import java.util.List;

@RestController
@RequestMapping("/api/v1/settings/portal-links")
@RequiredArgsConstructor
public class PortalLinkController {
    private final PortalLinkService service;
    @GetMapping
    public R<List<PortalLink>> get() { return R.ok(service.get()); }
    @PutMapping
    @RequireGlobalAdmin
    public R<List<PortalLink>> save(@RequestBody List<PortalLink> links) { return R.ok(service.save(links)); }
}
