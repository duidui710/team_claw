package vip.mate.workspace.core.service;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vip.mate.auth.model.UserEntity;
import vip.mate.exception.MateClawException;
import vip.mate.workspace.core.model.WorkspaceEntity;

import java.nio.file.Path;

/** Account-owned defaults, separate from the legacy shared default workspace. */
@Service
@RequiredArgsConstructor
public class PersonalWorkspaceService {
    private final WorkspaceService workspaceService;
    private final JdbcTemplate jdbcTemplate;

    @Value("${mateclaw.workspace.personal-default-enabled:false}")
    private boolean enabled;
    @Value("${mateclaw.workspace.sandbox.root:${user.dir}/data/workspace}")
    private String workspaceRoot;

    public boolean isEnabled() { return enabled; }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public WorkspaceEntity getOrCreate(UserEntity user) {
        if (user == null || user.getId() == null) throw new MateClawException(401, "Authentication required");
        // Lock before the first workspace read: this also avoids stale snapshots
        // under MySQL REPEATABLE READ and MyBatis first-level select caching.
        jdbcTemplate.queryForObject("SELECT id FROM mate_user WHERE id = ? AND deleted = 0 FOR UPDATE",
                Long.class, user.getId());
        String slug = "personal-" + user.getId();
        WorkspaceEntity existing = workspaceService.getBySlug(slug);
        if (existing != null) return requireOwner(existing, user.getId());
        // Reuse an already-provisioned, genuinely private account workspace.
        // Do not adopt a team/shared workspace just because the account owns it.
        existing = findProvisionedPersonal(user.getId());
        if (existing != null) return existing;
        WorkspaceEntity workspace = new WorkspaceEntity();
        workspace.setSlug(slug);
        workspace.setName("个人默认工作区");
        workspace.setDescription("仅供该账号使用的个人默认工作区");
        workspace.setBasePath(Path.of(workspaceRoot).toAbsolutePath().normalize().resolve(slug).toString());
        return workspaceService.create(workspace, user.getId());
    }

    private WorkspaceEntity requireOwner(WorkspaceEntity workspace, Long userId) {
        if (!userId.equals(workspace.getOwnerId()))
            throw new MateClawException(403, "Personal workspace owner mismatch");
        return workspace;
    }

    private WorkspaceEntity findProvisionedPersonal(Long userId) {
        var ids = jdbcTemplate.queryForList("""
                SELECT w.id FROM mate_workspace w
                WHERE w.owner_id = ? AND w.deleted = 0 AND w.description = ?
                  AND NOT EXISTS (SELECT 1 FROM mate_workspace_member m
                                  WHERE m.workspace_id = w.id AND m.deleted = 0 AND m.user_id <> ?)
                ORDER BY w.create_time, w.id
                """, Long.class, userId, "创建用户时自动初始化的个人工作区", userId);
        if (ids.isEmpty()) return null;
        var workspace = requireOwner(workspaceService.getById(ids.getFirst()), userId);
        // Only adopt legacy defaults with an inherited filesystem root. Preserve
        // explicitly configured old workspaces instead of repointing their files.
        String personalPath = Path.of(workspaceRoot).toAbsolutePath().normalize().resolve("personal-" + userId).toString();
        if (workspace.getBasePath() != null && !workspace.getBasePath().isBlank()
                && !personalPath.equals(workspace.getBasePath())) return null;
        if (!personalPath.equals(workspace.getBasePath())) {
            workspace.setBasePath(personalPath);
            workspaceService.update(workspace);
        }
        return workspace;
    }
}
