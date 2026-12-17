package vip.mate.auth.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vip.mate.auth.model.UserEntity;
import vip.mate.workspace.core.model.WorkspaceEntity;
import vip.mate.workspace.core.service.WorkspaceService;

/**
 * Provisions a platform account together with its initial personal workspace.
 * Keeping this as one transaction prevents half-created accounts that have no
 * workspace (or an orphan workspace without its owner).
 */
@Service
@RequiredArgsConstructor
public class UserProvisioningService {

    private final AuthService authService;
    private final WorkspaceService workspaceService;
    private final vip.mate.workspace.core.service.PersonalWorkspaceService personalWorkspaceService;

    @Transactional
    public UserEntity createUserWithDefaultWorkspace(UserEntity user) {
        UserEntity createdUser = authService.createUser(user);
        if (personalWorkspaceService.isEnabled()) {
            personalWorkspaceService.getOrCreate(createdUser);
            return createdUser;
        }

        WorkspaceEntity workspace = new WorkspaceEntity();
        String displayName = createdUser.getNickname();
        if (displayName == null || displayName.isBlank()) {
            displayName = createdUser.getUsername();
        }
        workspace.setName(displayName + " 的工作区");
        workspace.setDescription("创建用户时自动初始化的个人工作区");
        // Leave slug empty: WorkspaceService creates a collision-safe slug.
        workspaceService.create(workspace, createdUser.getId());

        return createdUser;
    }
}
