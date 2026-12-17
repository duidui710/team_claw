package vip.mate.wiki.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vip.mate.agent.model.AgentEntity;
import vip.mate.agent.repository.AgentMapper;
import vip.mate.exception.MateClawException;
import vip.mate.workspace.core.model.WorkspaceEntity;
import vip.mate.workspace.core.repository.WorkspaceMapper;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Persists the workspace-wide "automatically search knowledge bases" switch.
 *
 * <p>The flag deliberately lives in {@code mate_workspace.settings_json}: it
 * applies to every conversation in one workspace, and never changes the
 * visibility boundary between workspaces.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WikiAutoRetrievalSettingsService {

    public static final String SETTING_KEY = "wikiAutoRetrievalEnabled";

    private final WorkspaceMapper workspaceMapper;
    private final AgentMapper agentMapper;
    private final ObjectMapper objectMapper;

    public boolean isEnabled(Long workspaceId) {
        if (workspaceId == null) {
            return false;
        }
        WorkspaceEntity workspace = workspaceMapper.selectById(workspaceId);
        if (workspace == null) {
            return false;
        }
        Object value = readSettings(workspace).get(SETTING_KEY);
        return value instanceof Boolean enabled
                ? enabled
                : value != null && Boolean.parseBoolean(value.toString());
    }

    public boolean isEnabledForAgent(Long agentId) {
        if (agentId == null) {
            return false;
        }
        AgentEntity agent = agentMapper.selectById(agentId);
        return agent != null && isEnabled(agent.getWorkspaceId());
    }

    @Transactional
    public boolean setEnabled(Long workspaceId, boolean enabled) {
        WorkspaceEntity workspace = workspaceMapper.selectById(workspaceId);
        if (workspace == null) {
            throw new MateClawException("err.workspace.not_found", "工作区不存在: " + workspaceId);
        }
        Map<String, Object> settings = readSettings(workspace);
        settings.put(SETTING_KEY, enabled);
        try {
            WorkspaceEntity patch = new WorkspaceEntity();
            patch.setId(workspaceId);
            patch.setSettingsJson(objectMapper.writeValueAsString(settings));
            workspaceMapper.updateById(patch);
            return enabled;
        } catch (Exception e) {
            throw new MateClawException("保存知识库自动检索设置失败: " + e.getMessage());
        }
    }

    private Map<String, Object> readSettings(WorkspaceEntity workspace) {
        String json = workspace.getSettingsJson();
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(
                    json, new TypeReference<Map<String, Object>>() {});
            return parsed != null ? new LinkedHashMap<>(parsed) : new LinkedHashMap<>();
        } catch (Exception e) {
            log.warn("Invalid settings_json for workspace {}; preserving no malformed values",
                    workspace.getId());
            return new LinkedHashMap<>();
        }
    }
}
