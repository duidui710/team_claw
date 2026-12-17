import java.sql.*;
import java.util.Properties;

/** Read-only credential/TLS/schema preflight. Does not bootstrap Spring/Flyway. */
public final class DbPreflight {
    private static final String URL = "jdbc:mysql://pxc-unrrps8jf683n9.mysql.rds.ops.cloud.ciic.cn:3306/mateclaw_prod?sslMode=VERIFY_IDENTITY&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=false&connectTimeout=10000&socketTimeout=15000";
    private static String sanitize(String text, String password) {
        if (text == null) return "";
        String result = password == null || password.isEmpty() ? text : text.replace(password, "[REDACTED]");
        return result.replace('\n', ' ').replace('\r', ' ');
    }
    public static void main(String[] args) {
        if (args.length == 1 && args[0].equals("--self-test")) {
            if (!sanitize("before-example-secret-after", "example-secret").equals("before-[REDACTED]-after")) throw new AssertionError();
            System.out.println("PREFLIGHT_SELF_TEST_PASS (no database connection)");
            return;
        }
        String password = System.getenv("DB_PASSWORD");
        try {
            if (!URL.equals(System.getenv("DB_JDBC_URL"))) throw new IllegalStateException("Production JDBC URL differs from verified configuration");
            String user = System.getenv("DB_USERNAME");
            if (user == null || user.isBlank() || password == null || password.isEmpty()) throw new IllegalStateException("Missing credential");
            Class.forName("com.mysql.cj.jdbc.Driver");
            Properties properties = new Properties();
            properties.setProperty("user", user);
            properties.setProperty("password", password);
            DriverManager.setLoginTimeout(20);
            try (Connection connection = DriverManager.getConnection(URL, properties)) {
                try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery("SELECT DATABASE(), @@character_set_database, @@collation_database")) {
                    if (!result.next() || !"mateclaw_prod".equals(result.getString(1))) throw new IllegalStateException("Wrong database");
                    if (!"utf8mb4".equalsIgnoreCase(result.getString(2))) throw new IllegalStateException("Expected utf8mb4");
                    System.out.println("DATABASE=mateclaw_prod CHARACTER_SET=" + result.getString(2) + " COLLATION=" + result.getString(3));
                }
                try (PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = ?")) {
                    statement.setString(1, "mateclaw_prod");
                    try (ResultSet result = statement.executeQuery()) {
                        result.next();
                        long count = result.getLong(1);
                        System.out.println("EXISTING_TABLES=" + count);
                        if (count != 0) throw new IllegalStateException("Database is no longer empty; review before initial deployment");
                    }
                }
            }
            System.out.println("DB_LOGIN_PREFLIGHT_OK TLS=VERIFY_IDENTITY READ_ONLY_SQL_ONLY");
            System.out.println("No tables, users or application data were created. DDL permissions not tested.");
        } catch (Exception error) {
            System.err.println("DB_LOGIN_PREFLIGHT_FAILED type=" + error.getClass().getSimpleName());
            if (error instanceof SQLException sql) System.err.println("SQL_STATE=" + sql.getSQLState() + " ERROR_CODE=" + sql.getErrorCode());
            for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                System.err.println(cause.getClass().getSimpleName() + ": " + sanitize(cause.getMessage(), password));
            }
            System.err.println("Do not disable TLS verification or repair/delete migration history to bypass this failure.");
            System.exit(1);
        }
    }
}
