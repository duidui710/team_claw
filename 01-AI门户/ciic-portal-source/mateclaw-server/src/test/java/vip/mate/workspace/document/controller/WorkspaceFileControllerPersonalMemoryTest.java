package vip.mate.workspace.document.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;
import vip.mate.memory.identity.MemoryOwnerResolver;
import vip.mate.memory.identity.MemoryScope;
import vip.mate.workspace.document.WorkspaceFileService;
import vip.mate.workspace.document.WorkspaceMemoryArchiveService;
import vip.mate.workspace.document.model.WorkspaceFileEntity;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkspaceFileControllerPersonalMemoryTest {

    private WorkspaceFileService workspaceFileService;
    private MemoryOwnerResolver ownerResolver;
    private WorkspaceFileController controller;

    @BeforeEach
    void setUp() {
        workspaceFileService = mock(WorkspaceFileService.class);
        ownerResolver = mock(MemoryOwnerResolver.class);
        controller = new WorkspaceFileController(
                workspaceFileService,
                mock(WorkspaceMemoryArchiveService.class),
                ownerResolver);
    }

    @Test
    void listUsesAuthenticatedUsersOwnerAndDoesNotExposeOwnerKey() {
        Authentication authentication = mock(Authentication.class);
        when(authentication.getName()).thenReturn("alice");
        when(ownerResolver.resolveWebUser("alice")).thenReturn("user:alice");

        WorkspaceFileEntity file = new WorkspaceFileEntity();
        file.setFilename("structured/user.md");
        file.setFileSize(42L);
        file.setEnabled(true);
        file.setScope(MemoryScope.PERSONAL);
        file.setOwnerKey("user:alice");
        file.setUpdateTime(LocalDateTime.of(2026, 7, 24, 10, 0));
        when(workspaceFileService.listPersonalFiles(1000000001L, "user:alice"))
                .thenReturn(List.of(file));

        var response = controller.listPersonalMemoryFiles(1000000001L, authentication);

        assertEquals(1, response.getData().size());
        var view = response.getData().getFirst();
        assertEquals("structured/user.md", view.filename());
        assertEquals(MemoryScope.PERSONAL, view.scope());
        assertNull(view.content());
        verify(workspaceFileService).listPersonalFiles(1000000001L, "user:alice");
    }
}
