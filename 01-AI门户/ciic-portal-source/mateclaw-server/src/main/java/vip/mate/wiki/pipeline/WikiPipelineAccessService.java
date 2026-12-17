package vip.mate.wiki.pipeline;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import vip.mate.agent.binding.model.AgentSkillBinding;
import vip.mate.agent.binding.repository.AgentSkillBindingMapper;
import vip.mate.agent.model.AgentEntity;
import vip.mate.agent.repository.AgentMapper;
import vip.mate.exception.MateClawException;
import vip.mate.skill.model.SkillEntity;
import vip.mate.skill.repository.SkillMapper;
import vip.mate.wiki.model.WikiKnowledgeBaseEntity;
import vip.mate.wiki.repository.WikiKnowledgeBaseMapper;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Pipeline capability scope is derived from the persisted KB and agent, never owner_agent alone. */
@Service
@RequiredArgsConstructor
public class WikiPipelineAccessService {
    private final WikiKnowledgeBaseMapper kbMapper;
    private final AgentMapper agentMapper;
    private final SkillMapper skillMapper;
    private final AgentSkillBindingMapper bindingMapper;
    private static final Set<String> BLOCKED = Set.of("FAILED", "BLOCKED", "REJECTED");

    public WikiKnowledgeBaseEntity requireOwner(Long kbId, Long ownerAgentId) {
        var kb = kbId == null ? null : kbMapper.selectById(kbId);
        var agent = ownerAgentId == null ? null : agentMapper.selectById(ownerAgentId);
        if (kb == null || kb.getWorkspaceId() == null || kb.getWorkspaceId() <= 0
                || agent == null || !Objects.equals(kb.getWorkspaceId(), agent.getWorkspaceId())
                || Boolean.FALSE.equals(agent.getEnabled())
                || (kb.getDeleted() != null && kb.getDeleted() != 0)
                || (agent.getDeleted() != null && agent.getDeleted() != 0)) deny();
        return kb;
    }

    public SkillEntity requireSkill(Long kbId, Long ownerAgentId, String name) {
        var kb = requireOwner(kbId, ownerAgentId);
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Skill name is required");
        AgentEntity agent = agentMapper.selectById(ownerAgentId);
        if (Boolean.TRUE.equals(agent.getSkillsDisabled())) deny();
        var candidates = skillMapper.selectList(new LambdaQueryWrapper<SkillEntity>()
                .eq(SkillEntity::getName, name)
                .and(w -> w.eq(SkillEntity::getWorkspaceId, kb.getWorkspaceId()).or().eq(SkillEntity::getBuiltin, true)));
        // Prefer an own private skill over a builtin of the same name; never fall back to another workspace.
        List<SkillEntity> own = candidates.stream().filter(s -> !Boolean.TRUE.equals(s.getBuiltin())
                && Objects.equals(s.getWorkspaceId(), kb.getWorkspaceId())).toList();
        List<SkillEntity> allowed = own.isEmpty()
                ? candidates.stream().filter(s -> Boolean.TRUE.equals(s.getBuiltin())).toList() : own;
        if (allowed.size() != 1) throw new MateClawException(403, "Skill unavailable in this workspace");
        SkillEntity skill = allowed.getFirst();
        if (Boolean.FALSE.equals(skill.getEnabled()) || (skill.getDeleted() != null && skill.getDeleted() != 0)
                || (skill.getSecurityScanStatus() != null
                && BLOCKED.contains(skill.getSecurityScanStatus().trim().toUpperCase(java.util.Locale.ROOT)))) deny();
        var bindings = bindingMapper.selectList(new LambdaQueryWrapper<AgentSkillBinding>()
                .eq(AgentSkillBinding::getAgentId, ownerAgentId).eq(AgentSkillBinding::getDeleted, 0));
        // Preserve the established no-bindings=inherit behavior within the safe workspace catalog.
        if (!bindings.isEmpty() && bindings.stream().noneMatch(b -> Boolean.TRUE.equals(b.getEnabled())
                && Objects.equals(b.getSkillId(), skill.getId()))) deny();
        return skill;
    }

    public void validateSteps(Long kbId, Long ownerAgentId, List<Map<String, Object>> steps) {
        requireOwner(kbId, ownerAgentId);
        for (var step : steps) {
            if (!"skill".equals(step.get("executor"))) continue;
            var config = step.get("config") instanceof Map<?, ?> m ? m : step;
            Object value = config.get("skill");
            if (!(value instanceof String name) || name.isBlank())
                throw new IllegalArgumentException("Skill name is required");
            if (Boolean.TRUE.equals(config.get("run_script")) || "true".equalsIgnoreCase(String.valueOf(config.get("run_script"))))
                throw new IllegalArgumentException("Pipeline skill script execution is not permitted");
            requireSkill(kbId, ownerAgentId, name);
        }
    }

    private static void deny() { throw new MateClawException(403, "Pipeline capability access denied"); }
}
