package vip.mate.workspace.core.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import vip.mate.auth.model.UserEntity;
import vip.mate.exception.MateClawException;
import vip.mate.workspace.core.model.WorkspaceEntity;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PersonalWorkspaceServiceTest {
    private final WorkspaceService workspaces = mock(WorkspaceService.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PersonalWorkspaceService service = new PersonalWorkspaceService(workspaces, jdbc);

    @BeforeEach void setup() {
        ReflectionTestUtils.setField(service, "workspaceRoot", "data/test-personal-workspaces");
        when(workspaces.create(any(), anyLong())).thenAnswer(call -> {
            WorkspaceEntity entity = call.getArgument(0);
            Long userId = call.getArgument(1);
            entity.setOwnerId(userId);
            entity.setId(1000L + userId);
            return entity;
        });
    }
    @Test void accountsReceiveDifferentWorkspacesAndFilesystemRoots() {
        var alice = service.getOrCreate(user(11));
        var bob = service.getOrCreate(user(22));
        assertNotEquals(alice.getId(), bob.getId());
        assertEquals("personal-11", alice.getSlug());
        assertEquals(11L, alice.getOwnerId());
        assertNotEquals(alice.getBasePath(), bob.getBasePath());
        verify(jdbc).queryForObject(anyString(), eq(Long.class), eq(11L));
        verify(jdbc).queryForObject(anyString(), eq(Long.class), eq(22L));
    }
    @Test void repeatedLoginReusesTheOwnedDefault() {
        var owned = workspace(42L, 11L);
        when(workspaces.getBySlug("personal-11")).thenReturn(owned);
        assertSame(owned, service.getOrCreate(user(11)));
        verify(workspaces, never()).create(any(), anyLong());
        verify(jdbc).queryForObject(anyString(), eq(Long.class), eq(11L));
    }
    @Test void takesTheAccountLockBeforeTheFirstWorkspaceRead() {
        var owned = workspace(42L, 11L);
        when(workspaces.getBySlug("personal-11")).thenReturn(owned);
        assertSame(owned, service.getOrCreate(user(11)));
        var order = inOrder(jdbc, workspaces);
        order.verify(jdbc).queryForObject(anyString(), eq(Long.class), eq(11L));
        order.verify(workspaces).getBySlug("personal-11");
        verify(workspaces, never()).create(any(), anyLong());
    }
    @Test void aReservedSlugOwnedByAnotherUserIsNeverReused() {
        when(workspaces.getBySlug("personal-11")).thenReturn(workspace(42L, 22L));
        assertThrows(MateClawException.class, () -> service.getOrCreate(user(11)));
        verify(workspaces, never()).create(any(), anyLong());
    }
    @Test void cannotCreateForAnAnonymousUser() {
        assertThrows(MateClawException.class, () -> service.getOrCreate(null));
        verifyNoInteractions(workspaces, jdbc);
    }
    @Test void reusesTheExistingPrivateWorkspaceProvisionedForTheAccount() {
        var owned = workspace(42L, 11L);
        when(jdbc.queryForList(anyString(), eq(Long.class), eq(11L),
                eq("创建用户时自动初始化的个人工作区"), eq(11L))).thenReturn(java.util.List.of(42L));
        when(workspaces.getById(42L)).thenReturn(owned);
        assertSame(owned, service.getOrCreate(user(11)));
        assertTrue(owned.getBasePath().endsWith("personal-11"));
        verify(workspaces).update(owned);
        verify(workspaces, never()).create(any(), anyLong());
    }
    private static UserEntity user(long id) { var user = new UserEntity(); user.setId(id); return user; }
    private static WorkspaceEntity workspace(long id, long owner) {
        var entity = new WorkspaceEntity(); entity.setId(id); entity.setOwnerId(owner); return entity;
    }
}
