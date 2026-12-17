package vip.mate.auth.service;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;

class UserOrganizationMigrationTest {
    @ParameterizedTest
    @ValueSource(strings = {"h2", "mysql", "postgres", "kingbase"})
    void preservesExistingUsersAndAddsNullableProfileColumns(String dialect) throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:user-org-" + UUID.randomUUID(), "sa", "");
        try (var connection = ds.getConnection()) {
            var jdbc = new JdbcTemplate(ds);
            jdbc.execute("CREATE TABLE mate_user(id BIGINT PRIMARY KEY, username VARCHAR(100), role VARCHAR(20))");
            jdbc.update("INSERT INTO mate_user VALUES(1,'existing','user')");
            ScriptUtils.executeSqlScript(connection, new ClassPathResource(
                    "db/migration/" + dialect + "/V177__user_department_and_job_title.sql"));
            assertThat(jdbc.queryForObject("SELECT username FROM mate_user WHERE id=1", String.class)).isEqualTo("existing");
            assertThat(jdbc.queryForObject("SELECT department FROM mate_user WHERE id=1", String.class)).isNull();
            assertThat(jdbc.queryForObject("SELECT job_title FROM mate_user WHERE id=1", String.class)).isNull();
            jdbc.update("UPDATE mate_user SET department=?,job_title=? WHERE id=1", "技术部", "工程师");
            assertThat(jdbc.queryForObject("SELECT job_title FROM mate_user WHERE id=1", String.class)).isEqualTo("工程师");
        }
    }
}
