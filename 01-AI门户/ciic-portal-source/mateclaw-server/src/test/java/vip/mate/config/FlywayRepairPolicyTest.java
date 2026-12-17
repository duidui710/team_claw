package vip.mate.config;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;

class FlywayRepairPolicyTest {
    @Test void defaultDoesNotRepairAndValidationFailureIsNotSilenced() {
        var flyway = mock(Flyway.class); var env = new MockEnvironment(); env.setActiveProfiles("polardbx");
        when(flyway.migrate()).thenThrow(new IllegalStateException("checksum mismatch"));
        assertThatThrownBy(() -> new FlywayRepairConfig().flywayInitializer(flyway, false, env).afterPropertiesSet())
                .hasMessageContaining("checksum mismatch");
        verify(flyway, never()).repair();
    }
    @Test void productionProfileCannotEnableAutomaticRepair() {
        var flyway = mock(Flyway.class); var env = new MockEnvironment(); env.setActiveProfiles("polardbx");
        assertThatThrownBy(() -> new FlywayRepairConfig().flywayInitializer(flyway, true, env).afterPropertiesSet())
                .hasMessageContaining("forbidden");
        verifyNoInteractions(flyway);
    }
    @Test void explicitLocalRepairStillWorks() throws Exception {
        var flyway = mock(Flyway.class); var env = new MockEnvironment(); env.setActiveProfiles("dev");
        new FlywayRepairConfig().flywayInitializer(flyway, true, env).afterPropertiesSet();
        var order = inOrder(flyway); order.verify(flyway).repair(); order.verify(flyway).migrate();
    }
}
