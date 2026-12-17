package vip.mate.usercenter.configuration;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * PostgreSQL stays the local development database; MySQL / PolarDB-X is the
 * production target (the company operates no PostgreSQL platform). This class
 * centralizes the few dialect differences: transaction-scoped advisory locks,
 * shared row locks, and the array/JSON policy columns.
 */
@Component
public class SqlDialect {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final DataSource dataSource;
    private volatile Boolean mysql;

    public SqlDialect(DataSource dataSource) { this.dataSource = dataSource; }

    /** PolarDB-X reports its own product name, so the JDBC URL is checked as well. */
    public boolean mysql() {
        Boolean value = mysql;
        if (value == null) {
            try (var connection = dataSource.getConnection()) {
                var metadata = connection.getMetaData();
                String product = metadata.getDatabaseProductName() == null ? "" : metadata.getDatabaseProductName().toLowerCase();
                String url = metadata.getURL() == null ? "" : metadata.getURL().toLowerCase();
                value = product.contains("mysql") || product.contains("mariadb") || url.startsWith("jdbc:mysql");
            } catch (SQLException e) { throw new IllegalStateException("Cannot detect database dialect", e); }
            mysql = value;
        }
        return value;
    }

    /**
     * Transaction-scoped mutex with PostgreSQL advisory-lock semantics: must be
     * called inside a transaction and is released on commit or rollback. On
     * MySQL this uses a dedicated lock row table (uc_advisory_lock) because
     * PolarDB-X has no advisory locks and GET_LOCK is session-scoped, which
     * does not survive connection pooling.
     */
    public void lock(JdbcTemplate jdbc, String key, int slot) {
        if (!mysql()) { jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, ?))", key, slot); return; }
        String lockKey = sha256(slot + ":" + key);
        jdbc.update("INSERT INTO uc_advisory_lock(lock_key) VALUES (?) ON DUPLICATE KEY UPDATE lock_key=lock_key", lockKey);
        jdbc.queryForList("SELECT lock_key FROM uc_advisory_lock WHERE lock_key=? FOR UPDATE", lockKey);
    }

    /** Shared row lock on PostgreSQL; exclusive on MySQL ("FOR SHARE OF table" is not portable there). */
    public String shareLock() { return mysql() ? "FOR UPDATE" : "FOR SHARE"; }

    public String shareLockOf(String table) { return mysql() ? "FOR UPDATE" : "FOR SHARE OF " + table; }

    public String updateLockOf(String table) { return mysql() ? "FOR UPDATE" : "FOR UPDATE OF " + table; }

    /** Placeholder for writing a string list column: JSON on MySQL, text[] cast on PostgreSQL. */
    public String listPlaceholder() { return mysql() ? "CAST(? AS JSON)" : "?::text[]"; }

    /** Encodes a string list for uc_application_policy: JSON on MySQL, array literal on PostgreSQL. */
    public Object encodeList(List<String> values) {
        if (mysql()) {
            try { return JSON.writeValueAsString(values); }
            catch (IOException e) { throw new IllegalArgumentException("Cannot serialize policy list", e); }
        }
        return "{" + values.stream().map(v -> "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .collect(Collectors.joining(",")) + "}";
    }

    /** Decodes uc_application_policy columns: json on MySQL, text[] on PostgreSQL. */
    public List<String> decodeList(ResultSet r, String column) throws SQLException {
        if (!mysql()) return Arrays.asList((String[]) r.getArray(column).getArray());
        try { return JSON.readValue(r.getString(column), new TypeReference<List<String>>() {}); }
        catch (IOException e) { throw new SQLException("Cannot parse policy column " + column, e); }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
}
