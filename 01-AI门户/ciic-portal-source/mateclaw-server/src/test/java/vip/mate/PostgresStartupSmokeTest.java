package vip.mate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** CI-only smoke test: runs every Flyway migration against a real PostgreSQL instance. */
@ActiveProfiles("postgres")
@EnabledIfEnvironmentVariable(named = "MATECLAW_POSTGRES_TEST", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class PostgresStartupSmokeTest {

    @Test
    void applicationStartsAfterPostgresMigrations() {
        // Context startup is the assertion.
    }
}
