package vip.mate.mdm;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.flywaydb.core.Flyway;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.UUID;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Opt-in, actual MySQL 8 execution, confined to a fresh disposable LOCAL schema.
 * MDM_MYSQL_TEST_URL=jdbc:mysql://127.0.0.1:3306/
 * MDM_MYSQL_TEST_USER / MDM_MYSQL_TEST_PASSWORD supply the local test credentials.
 * Never point this at the company database. No H2 emulation is used here.
 */
@EnabledIfEnvironmentVariable(named = "MDM_MYSQL_TEST_URL", matches = ".+")
class MdmMysqlMigrationExecutionTest {
    Connection connection;
    JdbcTemplate jdbc;
    String schema;
    @TempDir Path migrations;

    @BeforeEach void setup() throws Exception {
        String url = System.getenv("MDM_MYSQL_TEST_URL");
        if (!url.matches("jdbc:mysql://(127\\.0\\.0\\.1|localhost)(:[0-9]+)?/.*"))
            throw new IllegalArgumentException("Only a disposable local MySQL instance is allowed");
        connection = DriverManager.getConnection(url,
                System.getenv().getOrDefault("MDM_MYSQL_TEST_USER", "root"),
                System.getenv().getOrDefault("MDM_MYSQL_TEST_PASSWORD", ""));
        jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
        schema = "mdm_v181_test_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.execute("CREATE DATABASE " + schema + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        connection.setCatalog(schema);
        jdbc.execute("CREATE TABLE mate_user(id BIGINT PRIMARY KEY, username VARCHAR(64) NOT NULL UNIQUE) "
                + "CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        jdbc.execute("CREATE TABLE mate_mdm_person(code VARCHAR(100) PRIMARY KEY, username VARCHAR(255) NOT NULL) "
                + "CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        jdbc.update("INSERT INTO mate_user VALUES(1,'existing'),(2,'ambiguous')");
    }

    @AfterEach void cleanup() throws Exception {
        if (connection != null) {
            try {
                if (schema != null) jdbc.execute("DROP DATABASE " + schema);
            } finally { connection.close(); }
        }
    }

    private void migrate() throws Exception {
        ScriptUtils.executeSqlScript(connection,
                new ClassPathResource("db/migration/mysql/V181__mdm_local_login_policy.sql"));
    }

    @Test void migratesFreshSchemaWithMixedCollations() throws Exception {
        jdbc.update("INSERT INTO mate_mdm_person VALUES('P1','existing')");
        migrate();
        assertThat(jdbc.queryForObject("SELECT mdm_person_code FROM mate_user WHERE id=1", String.class)).isEqualTo("P1");
        assertThat(jdbc.queryForObject("SELECT must_change_password FROM mate_user WHERE id=1", Boolean.class)).isTrue();
    }

    @Test void resumesBothColumnsAlreadyAddedAndAnEmptySnapshot() throws Exception {
        jdbc.execute("ALTER TABLE mate_user ADD COLUMN must_change_password BOOLEAN NOT NULL DEFAULT FALSE");
        jdbc.execute("ALTER TABLE mate_user ADD COLUMN mdm_person_code VARCHAR(128) NULL");
        migrate();
        migrate();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mate_user", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mate_user WHERE must_change_password=TRUE", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA=DATABASE() "
                + "AND TABLE_NAME='mate_user' AND INDEX_NAME='uk_mate_user_mdm_person_code' AND NON_UNIQUE=0", Integer.class)).isEqualTo(1);
    }

    @Test void resumesWithOnlyFirstColumnPresent() throws Exception {
        jdbc.execute("ALTER TABLE mate_user ADD COLUMN must_change_password BOOLEAN NOT NULL DEFAULT FALSE");
        migrate();
        assertThat(jdbc.queryForObject("SELECT COUNT(mdm_person_code) FROM mate_user", Integer.class)).isZero();
    }

    @Test void doesNotClaimAmbiguousNamesUnderPortalComparisonRules() throws Exception {
        // 0900 uses NO PAD, unicode_ci uses PAD SPACE. Group by the target rule.
        jdbc.update("INSERT INTO mate_mdm_person VALUES('P1','ambiguous'),('P2','ambiguous ')");
        migrate();
        assertThat(jdbc.queryForObject("SELECT mdm_person_code FROM mate_user WHERE id=2", String.class)).isNull();
    }

    @Test void reproducesOriginalFailureAndRecoversThroughRealFlywayWithoutResettingColumns() throws Exception {
        Path script = migrations.resolve("V181__mdm_local_login_policy.sql");
        Files.writeString(script, """
                ALTER TABLE mate_user ADD COLUMN must_change_password BOOLEAN NOT NULL DEFAULT FALSE;
                ALTER TABLE mate_user ADD COLUMN mdm_person_code VARCHAR(128) NULL;
                UPDATE mate_user u
                JOIN (SELECT username, MIN(code) AS code FROM mate_mdm_person
                      GROUP BY username HAVING COUNT(*) = 1) p ON p.username = u.username
                SET u.mdm_person_code = p.code WHERE u.mdm_person_code IS NULL;
                UPDATE mate_user SET must_change_password = TRUE WHERE mdm_person_code IS NOT NULL;
                CREATE UNIQUE INDEX uk_mate_user_mdm_person_code ON mate_user (mdm_person_code);
                """);
        var dataSource = new SingleConnectionDataSource(connection, true);
        var original = Flyway.configure().dataSource(dataSource).baselineOnMigrate(true)
                .baselineVersion("180").locations("filesystem:" + migrations.toAbsolutePath()).load();
        assertThatThrownBy(original::migrate).hasStackTraceContaining("Illegal mix of collations");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version='181' AND success=0", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(mdm_person_code) FROM mate_user", Integer.class)).isZero();

        Files.writeString(script, new ClassPathResource("db/migration/mysql/V181__mdm_local_login_policy.sql")
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        var fixed = Flyway.configure().dataSource(dataSource)
                .locations("filesystem:" + migrations.toAbsolutePath()).load();
        assertThatThrownBy(fixed::migrate).hasStackTraceContaining("failed migration");
        // Deliberately scoped failed-row cleanup, only inside this disposable test schema.
        assertThat(jdbc.update("DELETE FROM flyway_schema_history WHERE version='181' AND success=0")).isEqualTo(1);
        fixed.migrate();
        fixed.validate();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version='181' AND success=1", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mate_user", Integer.class)).isEqualTo(2);
    }
}
