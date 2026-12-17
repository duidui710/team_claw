package vip.mate.workspace.core.security;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoleCapabilitiesWikiPermissionTest {

    @Test
    void memberCanConfigureWikiButCannotDeleteWiki() {
        Set<String> capabilities = RoleCapabilities.forRole(RoleCapabilities.ROLE_MEMBER);

        assertTrue(capabilities.contains(Capability.VIEW_WIKI));
        assertTrue(capabilities.contains(Capability.UPLOAD_WIKI));
        assertTrue(capabilities.contains(Capability.MANAGE_WIKI));
        assertFalse(capabilities.contains(Capability.DELETE_WIKI));
    }

    @Test
    void adminAndOwnerCanDeleteWiki() {
        assertTrue(RoleCapabilities.forRole(RoleCapabilities.ROLE_ADMIN)
                .contains(Capability.DELETE_WIKI));
        assertTrue(RoleCapabilities.forRole(RoleCapabilities.ROLE_OWNER)
                .contains(Capability.DELETE_WIKI));
    }
}
