package vip.mate.memory.identity;

import org.junit.jupiter.api.Test;
import vip.mate.agent.context.ChatOrigin;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MemoryOwnerResolverTest {

    private final MemoryOwnerResolver resolver = new MemoryOwnerResolver();

    @Test
    void authenticatedWebUserUsesSameOwnerFormatAsChatMemory() {
        assertEquals("user:alice", resolver.resolveWebUser("alice"));
    }

    @Test
    void missingWebIdentityNeverMapsToAnotherUsersBucket() {
        assertEquals(MemoryOwnerResolver.SYSTEM_OWNER, resolver.resolveWebUser(null));
        assertEquals(MemoryOwnerResolver.SYSTEM_OWNER, resolver.resolveWebUser(" "));
        assertEquals(MemoryOwnerResolver.SYSTEM_OWNER, resolver.resolveWebUser("system"));
    }

    @Test
    void chatWritesDefaultToCurrentWorkspaceWhileGlobalOwnerRemainsStable() {
        ChatOrigin origin = ChatOrigin.web("conv-1", "alice", 42L, null);

        assertEquals("user:alice|workspace:42", resolver.resolve(origin));
        assertEquals("user:alice", resolver.resolveGlobal(origin));
        assertEquals("user:alice",
                MemoryOwnerResolver.globalOwnerKey(resolver.resolve(origin)));
        assertEquals(42L,
                MemoryOwnerResolver.workspaceId(resolver.resolve(origin)));
        assertEquals("workspace:42", MemoryOwnerResolver.workspaceSharedOwner(42L));
    }
}
