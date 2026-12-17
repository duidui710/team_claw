package vip.mate.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * Startup security validator — warns about insecure default configurations.
 *
 * @author MateClaw Team
 */
@Slf4j
@Component
@Order(1)
public class SecurityStartupValidator implements ApplicationRunner {

    private static final String DEFAULT_JWT_SECRET = "MateClaw-JWT-Secret-Key-2024-Please-Change-In-Production";
    private static final Set<String> PRODUCTION_PROFILES = Set.of("postgres", "mysql", "kingbase", "polardbx");

    private final Environment environment;

    public SecurityStartupValidator(Environment environment) {
        this.environment = environment;
    }

    @Value("${mateclaw.jwt.secret}")
    private String jwtSecret;

    @Value("${spring.h2.console.enabled:false}")
    private boolean h2ConsoleEnabled;

    @Value("${mateclaw.cors.allowed-origins:*}")
    private String corsOrigins;

    @Value("${mateclaw.setting.key:}")
    private String settingKey;

    @Value("${mateclaw.public-base-url:}")
    private String publicBaseUrl;

    @Override
    public void run(ApplicationArguments args) {
        if (isProductionProfile()) {
            List<String> violations = productionViolations();
            if (!violations.isEmpty()) {
                throw new IllegalStateException("Insecure production configuration: "
                        + String.join("; ", violations));
            }
            log.info("[Security] Production startup security check passed.");
            return;
        }

        boolean hasWarnings = false;

        if (!hasMinimumLength(jwtSecret, 32) || DEFAULT_JWT_SECRET.equals(jwtSecret)) {
            log.warn("╔══════════════════════════════════════════════════════════════╗");
            log.warn("║  SECURITY WARNING: Using default JWT secret!                ║");
            log.warn("║  Set JWT_SECRET environment variable for production.        ║");
            log.warn("╚══════════════════════════════════════════════════════════════╝");
            hasWarnings = true;
        }

        if (h2ConsoleEnabled) {
            log.warn("[Security] H2 Console is enabled at /h2-console. Set H2_CONSOLE_ENABLED=false in production.");
            hasWarnings = true;
        }

        if (corsOrigins == null || corsOrigins.isBlank() || "*".equals(corsOrigins.trim())) {
            log.warn("[Security] CORS allows all origins. Set MATECLAW_CORS_ALLOWED_ORIGINS in production.");
            hasWarnings = true;
        }

        if (!hasWarnings) {
            log.info("[Security] Startup security check passed.");
        }
    }

    private boolean isProductionProfile() {
        return Arrays.stream(environment.getActiveProfiles()).anyMatch(PRODUCTION_PROFILES::contains);
    }

    private List<String> productionViolations() {
        List<String> violations = new ArrayList<>();
        if (!hasMinimumLength(jwtSecret, 32) || DEFAULT_JWT_SECRET.equals(jwtSecret)) {
            violations.add("JWT_SECRET must be a non-default value of at least 32 characters");
        }
        if (!hasMinimumLength(settingKey, 32)) {
            violations.add("MATECLAW_SETTING_KEY must be at least 32 characters");
        }
        if (corsOrigins == null || corsOrigins.isBlank() || "*".equals(corsOrigins.trim())) {
            violations.add("MATECLAW_CORS_ALLOWED_ORIGINS must contain explicit origins");
        }
        if (publicBaseUrl == null || publicBaseUrl.isBlank()) {
            violations.add("MATECLAW_PUBLIC_BASE_URL must be configured");
        }
        if (h2ConsoleEnabled) {
            violations.add("H2 console must be disabled");
        }
        if (!environment.getProperty("mateclaw.workspace.personal-default-enabled", Boolean.class, true)) {
            violations.add("Personal workspace isolation must be enabled for this portal deployment");
        }
        return violations;
    }

    private static boolean hasMinimumLength(String value, int length) {
        return value != null && value.trim().length() >= length;
    }
}
