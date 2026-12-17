package vip.mate.skill.secret;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.service.AuthService;
import vip.mate.exception.MateClawException;
import vip.mate.skill.model.SkillEntity;
import vip.mate.skill.repository.SkillMapper;
import vip.mate.workspace.core.service.WorkspaceService;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;

class SkillSecretAccessServiceTest {
    private final SkillSecretService secrets = mock(SkillSecretService.class);
    private final SkillMapper skills = mock(SkillMapper.class);
    private final AuthService auth = mock(AuthService.class);
    private final WorkspaceService workspaces = mock(WorkspaceService.class);
    private final SkillSecretAccessService service = new SkillSecretAccessService(secrets, skills, auth, workspaces);
    private final SkillEntity skill = new SkillEntity();
    private final UserEntity user = new UserEntity();
    @BeforeEach void setup() {
        user.setId(1L); user.setUsername("alice"); user.setRole("user"); user.setEnabled(true);
        skill.setId(5L); skill.setBuiltin(false); skill.setWorkspaceId(11L); skill.setSkillType("dynamic");
        when(auth.findByUsername("alice")).thenReturn(user); when(skills.selectById(5L)).thenReturn(skill);
    }
    private void denyAll() {
        assertThatThrownBy(() -> service.list(5L, 11L, "alice")).isInstanceOf(MateClawException.class);
        assertThatThrownBy(() -> service.put(5L, "KEY", "synthetic", 11L, "alice")).isInstanceOf(MateClawException.class);
        assertThatThrownBy(() -> service.remove(5L, "KEY", 11L, "alice")).isInstanceOf(MateClawException.class);
        verifyNoInteractions(secrets);
    }
    @Test void allowsOwnWorkspaceOwnerWithoutGlobalAdmin() {
        service.list(5L, 11L, "alice"); service.put(5L, "KEY", "synthetic", 11L, "alice"); service.remove(5L, "KEY", 11L, "alice");
        verify(workspaces, times(3)).requirePermission(11L, 1L, "admin");
        verify(secrets).listSummaries(5L); verify(secrets).put(5L, "KEY", "synthetic"); verify(secrets).remove(5L, "KEY");
    }
    @Test void deniesForeignWorkspaceForAllOperations() { skill.setWorkspaceId(22L); denyAll(); }
    @Test void deniesBuiltinEvenIfItHasLocalWorkspaceId() { skill.setBuiltin(true); denyAll(); }
    @Test void deniesBuiltinTypeEvenWithoutBuiltinFlag() { skill.setSkillType("builtin"); denyAll(); }
    @Test void treatsNullWorkspaceAsGlobalNotPersonal() { skill.setWorkspaceId(null); denyAll(); }
    @Test void deniesMissingAndDisabledUser() { user.setEnabled(false); denyAll(); }
    @Test void deniesMissingSkillWithoutTouchingSecrets() { when(skills.selectById(5L)).thenReturn(null); denyAll(); }
    @Test void deniesInsufficientWorkspaceRoleBeforeReadingOrWritingSecret() {
        doThrow(new MateClawException(403, "denied")).when(workspaces).requirePermission(11L, 1L, "admin"); denyAll();
    }
    @Test void allowsGlobalAdminToManageGlobalSkill() {
        user.setRole("admin"); skill.setBuiltin(true); service.put(5L, "KEY", "synthetic", 11L, "alice");
        verify(secrets).put(5L, "KEY", "synthetic");
    }
    @Test void evenGlobalAdminCannotUseWrongWorkspaceForPrivateSkill() {
        user.setRole("admin"); skill.setWorkspaceId(22L); denyAll();
    }
}
