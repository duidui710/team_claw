package vip.mate.mdm;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import java.nio.charset.StandardCharsets;
import static org.assertj.core.api.Assertions.assertThat;

/** Resource guards only; these do not replace a real MySQL/PolarDB-X execution test. */
class MdmMysqlMigrationContractTest {
    private String sql() throws Exception {
        return new ClassPathResource("db/migration/mysql/V181__mdm_local_login_policy.sql")
                .getContentAsString(StandardCharsets.UTF_8);
    }

    @Test void comparesAndGroupsNamesUsingPortalCollation() throws Exception {
        assertThat(sql())
                .contains("SELECT username COLLATE utf8mb4_unicode_ci AS username")
                .contains("GROUP BY username COLLATE utf8mb4_unicode_ci")
                .contains("p.username COLLATE utf8mb4_unicode_ci = u.username COLLATE utf8mb4_unicode_ci")
                .contains("HAVING COUNT(*) = 1")
                .contains("WHERE u.mdm_person_code IS NULL");
    }

    @Test void guardsColumnsAndIndexForPartialMigrationRetry() throws Exception {
        assertThat(sql())
                .contains("INFORMATION_SCHEMA.COLUMNS")
                .contains("COLUMN_NAME = 'must_change_password'")
                .contains("COLUMN_NAME = 'mdm_person_code'")
                .contains("IF(@mdm_column_count = 0,")
                .contains("INFORMATION_SCHEMA.STATISTICS")
                .contains("IF(@mdm_index_count = 0,")
                .contains("CREATE UNIQUE INDEX uk_mate_user_mdm_person_code")
                .contains("DEALLOCATE PREPARE mdm_stmt");
    }

    @Test void doesNotBypassHistoryOrDropUserData() throws Exception {
        assertThat(sql().toUpperCase())
                .doesNotContain("FLYWAY_SCHEMA_HISTORY", "DROP TABLE", "DROP COLUMN", "TRUNCATE", "DELETE FROM")
                .contains("UPDATE MATE_USER SET MUST_CHANGE_PASSWORD = TRUE WHERE MDM_PERSON_CODE IS NOT NULL");
    }
}
