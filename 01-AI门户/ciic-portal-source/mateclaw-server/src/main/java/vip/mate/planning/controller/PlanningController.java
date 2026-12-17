package vip.mate.planning.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import vip.mate.common.result.R;
import vip.mate.planning.model.PlanEntity;
import vip.mate.planning.service.PlanningService;
import vip.mate.workspace.core.annotation.RequireWorkspaceRole;
import java.security.Principal;

import java.util.List;

/**
 * 任务规划接口
 *
 * @author MateClaw Team
 */
@Tag(name = "任务规划")
@RestController
@RequestMapping("/api/v1/plans")
@RequiredArgsConstructor
public class PlanningController {

    private final PlanningService planningService;

    @Operation(summary = "获取当前账号、当前工作区的任务计划")
    @GetMapping
    @RequireWorkspaceRole("viewer")
    public R<List<PlanEntity>> list(@RequestParam(required = false) String agentId,
                                    @RequestParam(required = false, defaultValue = "100") int limit,
                                    @RequestHeader("X-Workspace-Id") Long workspaceId, Principal principal) {
        return R.ok(planningService.listOwnedPlans(agentId, limit,
                principal == null ? null : principal.getName(), workspaceId));
    }

    @Operation(summary = "获取计划详情（含步骤）")
    @GetMapping("/{id}")
    @RequireWorkspaceRole("viewer")
    public R<PlanEntity> getPlan(@PathVariable Long id,
                               @RequestHeader("X-Workspace-Id") Long workspaceId, Principal principal) {
        return R.ok(planningService.getOwnedPlanWithSteps(id,
                principal == null ? null : principal.getName(), workspaceId));
    }
}
