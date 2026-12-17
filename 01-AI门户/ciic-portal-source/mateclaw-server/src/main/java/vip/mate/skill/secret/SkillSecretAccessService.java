package vip.mate.skill.secret;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import vip.mate.auth.service.AuthService;
import vip.mate.exception.MateClawException;
import vip.mate.skill.model.SkillEntity;
import vip.mate.skill.repository.SkillMapper;
import vip.mate.workspace.core.service.WorkspaceService;

import java.util.List;
import java.util.Objects;

/** Authorized management facade. Internal skill execution keeps using SkillSecretService. */
@Service
@RequiredArgsConstructor
public class SkillSecretAccessService {
    private final SkillSecretService secretService;
    private final SkillMapper skillMapper;
    private final AuthService authService;
    private final WorkspaceService workspaceService;

    public List<SkillSecretService.SecretSummary> list(Long skillId, Long workspaceId, String username) {
        requireAccess(skillId, workspaceId, username);
        return secretService.listSummaries(skillId);
    }

    public void put(Long skillId, String key, String value, Long workspaceId, String username) {
        requireAccess(skillId, workspaceId, username);
        secretService.put(skillId, key, value);
    }

    public void remove(Long skillId, String key, Long workspaceId, String username) {
        requireAccess(skillId, workspaceId, username);
        secretService.remove(skillId, key);
    }

    private void requireAccess(Long skillId, Long workspaceId, String username) {
        if (username == null || username.isBlank()) throw new MateClawException(401, "Authentication required");
        var user = authService.findByUsername(username);
        if (user == null || !Boolean.TRUE.equals(user.getEnabled()))
            throw new MateClawException(401, "Authentication required");
        if (skillId == null || workspaceId == null || workspaceId <= 0)
            throw new MateClawException(403, "Skill access denied");
        SkillEntity skill = skillMapper.selectById(skillId);
        if (skill == null) throw new MateClawException(404, "Skill not found");
        boolean globalAdmin = "admin".equalsIgnoreCase(user.getRole());
        boolean globalSkill = Boolean.TRUE.equals(skill.getBuiltin())
                || "builtin".equalsIgnoreCase(skill.getSkillType()) || skill.getWorkspaceId() == null;
        if (globalSkill) {
            if (!globalAdmin) throw new MateClawException(403, "Global administrator role required");
            return;
        }
        if (!Objects.equals(skill.getWorkspaceId(), workspaceId))
            throw new MateClawException(403, "Skill access denied");
        if (!globalAdmin) workspaceService.requirePermission(workspaceId, user.getId(), "admin");
    }
}
