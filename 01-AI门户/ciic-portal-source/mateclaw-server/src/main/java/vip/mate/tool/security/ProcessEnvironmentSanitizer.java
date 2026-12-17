package vip.mate.tool.security;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Removes server credentials before starting tools, skills or MCP child processes. */
public final class ProcessEnvironmentSanitizer {

    private static final Set<String> SENSITIVE_MARKERS = Set.of(
            "KEY", "SECRET", "TOKEN", "PASSWORD", "CREDENTIAL");

    private ProcessEnvironmentSanitizer() {
    }

    public static void scrubInheritedSecrets(Map<String, String> environment) {
        environment.keySet().removeIf(ProcessEnvironmentSanitizer::isSensitiveName);
    }

    static boolean isSensitiveName(String name) {
        if (name == null) return false;
        String normalized = name.toUpperCase(Locale.ROOT);
        return SENSITIVE_MARKERS.stream().anyMatch(normalized::contains);
    }
}
