package vip.mate.auth.service;

import org.junit.jupiter.api.Test;
import vip.mate.exception.MateClawException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PasswordPolicyTest {

    private final PasswordPolicy policy = new PasswordPolicy();

    @Test
    void acceptsLongPasswordWithThreeCharacterCategories() {
        assertDoesNotThrow(() -> policy.requireValid("Internal-2026"));
    }

    @Test
    void rejectsShortOrSingleCategoryPasswords() {
        assertThrows(MateClawException.class, () -> policy.requireValid("admin123"));
        assertThrows(MateClawException.class, () -> policy.requireValid("onlylowercase"));
    }
}
