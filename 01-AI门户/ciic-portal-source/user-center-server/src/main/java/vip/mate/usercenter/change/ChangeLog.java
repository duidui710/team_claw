package vip.mate.usercenter.change;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import vip.mate.usercenter.configuration.SqlDialect;

@Service
public class ChangeLog {
    private final JdbcTemplate jdbc;
    private final SqlDialect dialect;
    public ChangeLog(JdbcTemplate jdbc, SqlDialect dialect) { this.jdbc = jdbc; this.dialect = dialect; }

    @Transactional(propagation = Propagation.MANDATORY)
    public long append(String type, String id, long version, String source, String action) {
        Long cursor;
        if (dialect.mysql()) {
            // LAST_INSERT_ID(expr) is connection-scoped, so the increment stays
            // atomic on the transaction's single connection without RETURNING.
            jdbc.update("UPDATE uc_change_clock SET value = LAST_INSERT_ID(value + 1) WHERE id = 1");
            cursor = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        } else {
            cursor = jdbc.queryForObject(
                    "UPDATE uc_change_clock SET value = value + 1 WHERE id = 1 RETURNING value", Long.class);
        }
        jdbc.update(dialect.mysql() ? """
                INSERT INTO uc_change(`cursor`,event_id,entity_type,entity_id,entity_version,source_system,change_type)
                VALUES (?,?,?,?,?,?,?)
                """ : """
                INSERT INTO uc_change(cursor,event_id,entity_type,entity_id,entity_version,source_system,change_type)
                VALUES (?,?,?,?,?,?,?)
                """, cursor, UUID.randomUUID().toString(), type, id, version, source, action);
        return cursor;
    }
}
