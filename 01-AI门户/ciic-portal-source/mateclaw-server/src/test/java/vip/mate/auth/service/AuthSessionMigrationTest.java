package vip.mate.auth.service;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

class AuthSessionMigrationTest {
    @ParameterizedTest @ValueSource(strings = {"h2", "mysql", "postgres", "kingbase"})
    void oldAccountsArePreservedAndNewSessionsArePersisted(String dialect) throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:session-migration-" + UUID.randomUUID(), "sa", "");
        try (var connection = ds.getConnection()) {
            var jdbc = new JdbcTemplate(ds); jdbc.execute("CREATE TABLE mate_user(id BIGINT PRIMARY KEY, username VARCHAR(100))");
            jdbc.update("INSERT INTO mate_user VALUES(1,'existing')");
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/migration/" + dialect + "/V178__revocable_login_sessions.sql"));
            assertThat(jdbc.queryForObject("SELECT token_version FROM mate_user WHERE id=1", Long.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT username FROM mate_user WHERE id=1", String.class)).isEqualTo("existing");
            var sessions = new AuthSessionStore(jdbc); String sid = sessions.create(1L, System.currentTimeMillis()+60000);
            assertThat(new AuthSessionStore(jdbc).active(sid,1L)).isTrue();
        }
    }
}
