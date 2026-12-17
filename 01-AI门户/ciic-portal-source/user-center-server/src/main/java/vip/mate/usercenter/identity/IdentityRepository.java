package vip.mate.usercenter.identity;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import vip.mate.usercenter.configuration.SqlDialect;

@Repository
public class IdentityRepository {
    private final JdbcTemplate jdbc;
    private final SqlDialect dialect;
    public IdentityRepository(JdbcTemplate jdbc, SqlDialect dialect) { this.jdbc = jdbc; this.dialect = dialect; }

    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void lockAuthenticationPolicy(){
        jdbc.queryForList("SELECT id FROM uc_authentication_policy WHERE id=1 " + dialect.shareLock());
    }

    public Optional<CenterUser> find(String id) {
        return jdbc.query("SELECT * FROM uc_user WHERE id = ?", this::map, id).stream().findFirst();
    }

    public CenterUser lock(String id) {
        return jdbc.query("SELECT * FROM uc_user WHERE id = ? FOR UPDATE", this::map, id)
                .stream().findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown center identity"));
    }

    public Optional<CenterUser> external(String provider, String domain, String subject) {
        return jdbc.query("""
                SELECT u.* FROM uc_user u JOIN uc_external_identity e ON e.user_id = u.id
                WHERE e.provider = ? AND e.identity_domain = ? AND e.external_id = ?
                """, this::map, provider, domain, subject).stream().findFirst();
    }

    public Optional<CenterUser> person(String source, String code) {
        return jdbc.query("SELECT * FROM uc_user WHERE source_system = ? AND person_code = ?",
                this::map, source, code).stream().findFirst();
    }

    public List<CenterUser> bySource(String source) {
        return jdbc.query("SELECT * FROM uc_user WHERE source_system = ? ORDER BY id", this::map, source);
    }

    private CenterUser map(ResultSet r, int row) throws SQLException {
        return new CenterUser(r.getString("id"), r.getString("source_system"), r.getString("person_code"),
                r.getString("login_name"), r.getString("display_name"), r.getString("email"),
                r.getString("category"), r.getBoolean("active"), r.getBoolean("deleted"),
                r.getBoolean("locked"), r.getObject("source_version", Long.class),
                r.getLong("state_version"), r.getLong("credential_epoch"));
    }
}
