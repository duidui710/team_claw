package vip.mate.tool.security;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ProcessEnvironmentSanitizerTest {

    @Test
    void removesSensitiveNamesCaseInsensitivelyAndKeepsRuntimeVariables() {
        Map<String, String> env = new HashMap<>(Map.of(
                "jwt_secret", "secret",
                "Db_Password", "password",
                "providerApiToken", "token",
                "PATH", "/usr/bin",
                "LANG", "C.UTF-8"));

        ProcessEnvironmentSanitizer.scrubInheritedSecrets(env);

        assertFalse(env.containsKey("jwt_secret"));
        assertFalse(env.containsKey("Db_Password"));
        assertFalse(env.containsKey("providerApiToken"));
        assertEquals("/usr/bin", env.get("PATH"));
        assertEquals("C.UTF-8", env.get("LANG"));
    }
}
