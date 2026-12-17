package vip.mate.auth.service;

import org.springframework.stereotype.Component;
import vip.mate.exception.MateClawException;

/** Shared password policy for user creation, reset and self-service changes. */
@Component
public class PasswordPolicy {

    public static final int MIN_LENGTH = 10;

    public void requireValid(String password) {
        if (!isValid(password)) {
            throw new MateClawException("err.auth.password_weak", 400,
                    "密码至少 10 位，并至少包含大写字母、小写字母、数字、特殊字符中的三类");
        }
    }

    public boolean isValid(String password) {
        if (password == null || password.length() < MIN_LENGTH || password.isBlank()) return false;
        int categories = 0;
        if (password.chars().anyMatch(Character::isUpperCase)) categories++;
        if (password.chars().anyMatch(Character::isLowerCase)) categories++;
        if (password.chars().anyMatch(Character::isDigit)) categories++;
        if (password.chars().anyMatch(c -> !Character.isLetterOrDigit(c))) categories++;
        return categories >= 3;
    }
}
