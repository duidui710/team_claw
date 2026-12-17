package vip.mate.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecurityStartupValidatorTest {

    @Test
    void developmentProfileWarnsButStillStarts() {
        SecurityStartupValidator validator = validator("dev", "short", "*", "", "", true);
        assertThatCode(() -> validator.run(null)).doesNotThrowAnyException();
    }

    @Test
    void productionProfileRejectsMissingSecurityConfiguration() {
        SecurityStartupValidator validator = validator("postgres", "", "*", "", "", false);
        assertThatThrownBy(() -> validator.run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SECRET")
                .hasMessageContaining("MATECLAW_SETTING_KEY")
                .hasMessageContaining("MATECLAW_CORS_ALLOWED_ORIGINS")
                .hasMessageContaining("MATECLAW_PUBLIC_BASE_URL");
    }

    @Test
    void polarDbxProfileUsesProductionSecurityRules() {
        SecurityStartupValidator validator = validator("polardbx", "", "*", "", "", false);
        assertThatThrownBy(() -> validator.run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SECRET")
                .hasMessageContaining("MATECLAW_SETTING_KEY");
    }

    @Test
    void productionProfileAcceptsExplicitStrongConfiguration() {
        SecurityStartupValidator validator = validator(
                "postgres",
                "jwt-secret-with-at-least-thirty-two-characters",
                "https://mateclaw.example.com",
                "setting-key-with-at-least-thirty-two-characters",
                "https://mateclaw.example.com",
                false);
        assertThatCode(() -> validator.run(null)).doesNotThrowAnyException();
    }

    @Test void productionRejectsDisablingPersonalIsolation() {
        var validator = validator("polardbx", "jwt-secret-with-at-least-thirty-two-characters",
                "https://portal.example.org", "setting-key-with-at-least-thirty-two-characters", "https://portal.example.org", false);
        var environment = (MockEnvironment) ReflectionTestUtils.getField(validator, "environment");
        environment.setProperty("mateclaw.workspace.personal-default-enabled", "false");
        assertThatThrownBy(() -> validator.run(null)).hasMessageContaining("Personal workspace isolation");
    }

    private static SecurityStartupValidator validator(
            String profile,
            String jwt,
            String cors,
            String settingKey,
            String publicBaseUrl,
            boolean h2Console) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profile);
        SecurityStartupValidator validator = new SecurityStartupValidator(environment);
        ReflectionTestUtils.setField(validator, "jwtSecret", jwt);
        ReflectionTestUtils.setField(validator, "corsOrigins", cors);
        ReflectionTestUtils.setField(validator, "settingKey", settingKey);
        ReflectionTestUtils.setField(validator, "publicBaseUrl", publicBaseUrl);
        ReflectionTestUtils.setField(validator, "h2ConsoleEnabled", h2Console);
        return validator;
    }
}
