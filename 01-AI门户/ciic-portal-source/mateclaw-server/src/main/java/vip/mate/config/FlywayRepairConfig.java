package vip.mate.config;

import lombok.extern.slf4j.Slf4j;
import org.flywaydb.core.Flyway;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationInitializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import java.util.Arrays;
import java.util.Set;

/**
 * Flyway auto-repair configuration.
 * <p>
 * Replaces the default {@link FlywayMigrationInitializer} with one that
 * calls {@code flyway.repair()} before {@code flyway.migrate()}.
 * This handles failed migrations and checksum mismatches transparently
 * during version upgrades — especially important for Desktop app users
 * who cannot manually run CLI commands.
 *
 * @author MateClaw Team
 */
@Slf4j
@Configuration
public class FlywayRepairConfig {

    @Bean
    public FlywayMigrationInitializer flywayInitializer(Flyway flyway,
            @Value("${mateclaw.flyway.auto-repair:false}") boolean autoRepair, Environment environment) {
        return new FlywayMigrationInitializer(flyway, f -> {
            if (autoRepair) {
                if (Arrays.stream(environment.getActiveProfiles()).anyMatch(Set.of("postgres", "mysql", "kingbase", "polardbx")::contains))
                    throw new IllegalStateException("Automatic Flyway repair is forbidden for production database profiles; review migrations and repair manually after backup");
                log.warn("[Flyway] Explicit local auto-repair enabled; migration history will be repaired before migrate");
                f.repair();
            }
            f.migrate();
        });
    }
}
