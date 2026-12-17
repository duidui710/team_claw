package vip.mate.usercenter;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Integration-test database fixture. PostgreSQL is the default; run the whole
 * suite against MySQL with -Dtestdb=mysql (the PolarDB-X production target).
 * One server container is shared; each test class gets its own database to
 * preserve the isolation the per-class containers used to provide.
 */
public final class TestDatabaseSupport {
    private static final boolean MYSQL = "mysql".equalsIgnoreCase(System.getProperty("testdb", ""));
    private static JdbcDatabaseContainer<?> server;
    private static final Map<String, Handle> DATABASES = new ConcurrentHashMap<>();

    private TestDatabaseSupport() {}

    public static boolean mysql() { return MYSQL; }

    public static String migrationLocation() {
        return MYSQL ? "classpath:db/migration/mysql" : "classpath:db/migration/postgresql";
    }

    public static synchronized Handle database(String name) {
        if (server == null) {
            server = MYSQL
                    ? new MySQLContainer<>("mysql:8").withDatabaseName("server_fixture")
                            .withUsername("fixture").withPassword(UUID.randomUUID().toString())
                    // The created user has no CREATE DATABASE privilege; root is
                    // used for that (MySQLContainer sets the root password to
                    // the same value as the user password).
                    : new PostgreSQLContainer<>("postgres:16").withDatabaseName("server_fixture")
                            .withUsername("fixture").withPassword(UUID.randomUUID().toString());
            server.start();
            if (MYSQL) {
                // Non-SUPER users cannot create triggers with binlog enabled, and
                // lock-wait assertions read performance_schema.
                try (Connection c = DriverManager.getConnection(
                        "jdbc:mysql://%s:%d/server_fixture?useSSL=false&allowPublicKeyRetrieval=true".formatted(server.getHost(), server.getMappedPort(3306)),
                        "root", server.getPassword());
                     var statement = c.createStatement()) {
                    statement.execute("SET GLOBAL log_bin_trust_function_creators = 1");
                    statement.execute("GRANT SELECT ON performance_schema.* TO '" + server.getUsername() + "'@'%'");
                } catch (SQLException e) { throw new IllegalStateException("Cannot prepare MySQL server fixture", e); }
            }
        }
        return DATABASES.computeIfAbsent(name, n -> {
            String url = MYSQL
                    ? "jdbc:mysql://%s:%d/%s?preserveInstants=true&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&useUnicode=true&characterEncoding=UTF-8&useSSL=false&allowPublicKeyRetrieval=true"
                            .formatted(server.getHost(), server.getMappedPort(3306), n)
                    : "jdbc:postgresql://%s:%d/%s".formatted(server.getHost(), server.getMappedPort(5432), n);
            if (MYSQL) {
                try (Connection c = DriverManager.getConnection(
                        "jdbc:mysql://%s:%d/server_fixture?useSSL=false&allowPublicKeyRetrieval=true".formatted(server.getHost(), server.getMappedPort(3306)),
                        "root", server.getPassword());
                     var statement = c.createStatement()) {
                    statement.execute("CREATE DATABASE IF NOT EXISTS `" + n + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
                    statement.execute("GRANT ALL PRIVILEGES ON `" + n + "`.* TO '" + server.getUsername() + "'@'%'");
                } catch (SQLException e) { throw new IllegalStateException("Cannot create MySQL test database " + n, e); }
            } else {
                try (Connection c = DriverManager.getConnection(server.getJdbcUrl(), server.getUsername(), server.getPassword());
                     var statement = c.createStatement()) {
                    statement.execute("CREATE DATABASE \"" + n + "\"");
                } catch (SQLException e) { throw new IllegalStateException("Cannot create PostgreSQL test database " + n, e); }
            }
            return new Handle(url, server.getUsername(), server.getPassword());
        });
    }

    public record Handle(String url, String username, String password) {}
}
