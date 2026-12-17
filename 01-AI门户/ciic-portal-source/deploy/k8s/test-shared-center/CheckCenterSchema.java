import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Base64;
import java.util.Properties;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/** Read-only preflight for the r2 test release. Runs inside the current portal pod. */
public class CheckCenterSchema {
    static final String HISTORY = "uc_flyway_schema_history";
    static final Set<String> TABLES = Set.of(
        "uc_user", "uc_external_identity", "uc_org", "uc_user_org", "uc_change_clock",
        "uc_change", "uc_admin", "uc_signing_key", "uc_upstream_state", "uc_audit",
        "uc_application_policy", "uc_snapshot", "uc_advisory_lock", "oauth2_registered_client",
        "oauth2_authorization_consent", "oauth2_authorization", "uc_oauth_token_index",
        "uc_session", "uc_session_attributes", "uc_portal_migration", "uc_authentication_policy",
        "uc_client_lifecycle"
    );

    private static final Set<String> TEST_HOSTS = Set.of(
        "10.15.0.61", "pxc-unrq5qh9f74h90.mysql.rds.ops.cloud.ciic.cn");

    public static void main(String[] args) throws SQLException {
        if (args.length != 1 || !Set.of("plan", "check", "verify", "export-ca").contains(args[0])) {
            throw new IllegalArgumentException("Expected plan, check, verify or export-ca");
        }
        Map<String, String> env = System.getenv();
        String target = centerUrl(env);
        if ("export-ca".equals(args[0])) {
            exportPortalCa(target);
            return;
        }
        if ("plan".equals(args[0])) {
            // Private protocol: the launcher captures this stream, never logs it.
            List<String> files = tlsFiles(target);
            System.out.println(target);
            files.forEach(System.out::println);
            return;
        }
        try (Connection c = DriverManager.getConnection(target, env.get("DB_USERNAME"), env.get("DB_PASSWORD"))) {
            inspect(c, args[0]);
        } catch (SQLException e) {
            System.err.printf("Database check failed (SQL state %s, error %d).%n", e.getSQLState(), e.getErrorCode());
            System.exit(1);
        }
    }

    static String centerUrl(Map<String, String> env) {
        String url = null;
        for (String key : List.of("SPRING_DATASOURCE_HIKARI_JDBC_URL", "SPRING_DATASOURCE_URL", "DB_JDBC_URL")) {
            if (env.containsKey(key)) {
                url = env.get(key);
                break;
            }
        }
        if (url == null) {
            String host = env.getOrDefault("DB_HOST", "");
            String port = env.getOrDefault("DB_PORT", "3306");
            String db = env.getOrDefault("DB_NAME", "mateclaw");
            String ssl = env.getOrDefault("DB_USE_SSL", "true");
            if (!TEST_HOSTS.contains(host.toLowerCase(Locale.ROOT)) || !"3306".equals(port)
                    || !"mateclaw".equals(db) || !Set.of("true","false").contains(ssl.toLowerCase(Locale.ROOT))) {
                throw new IllegalStateException("Portal DB_HOST, DB_PORT, DB_NAME or DB_USE_SSL does not identify the test connection");
            }
            url = "jdbc:mysql://" + host + ":" + port + "/" + db + "?useSSL=" + ssl
                + "&allowPublicKeyRetrieval=false&connectTimeout=10000&socketTimeout=30000";
        }
        URI uri = jdbcUri(url);
        // Keep the portal's TLS, truststore, public-key and network settings exactly.
        // Only the user center's timestamp handling is different from the portal.
        List<String> options = new ArrayList<>();
        Map<String,String> properties = new LinkedHashMap<>();
        String query = uri.getRawQuery();
        if (query != null && !query.isEmpty()) {
            for (String raw : query.split("&")) {
                String[] parts = raw.split("=", 2);
                String name = decode(parts[0]).toLowerCase(Locale.ROOT);
                String value = parts.length == 2 ? decode(parts[1]) : "";
                properties.put(name, value);
                if (!Set.of("servertimezone", "connectiontimezone", "forceconnectiontimezonetosession", "preserveinstants").contains(name)) {
                    options.add(raw);
                }
            }
        }
        // If the portal uses JVM-level TLS stores, make them explicit for the UC driver.
        for (String kind : List.of("trust", "key")) {
            String jdbcPrefix = kind.equals("trust") ? "trustCertificateKeyStore" : "clientCertificateKeyStore";
            String fallbackKey = kind.equals("trust") ? "fallbacktosystemtruststore" : "fallbacktosystemkeystore";
            String jvmPrefix = "javax.net.ssl." + kind + "Store";
            String file = System.getProperty(jvmPrefix);
            if (file == null || file.isBlank() || properties.containsKey((jdbcPrefix+"Url").toLowerCase(Locale.ROOT))
                    || "false".equalsIgnoreCase(properties.get(fallbackKey))) continue;
            options.add(jdbcPrefix + "Url=" + encode(Path.of(file).toUri().toString()));
            for (String suffix : List.of("Type","Password")) {
                String v = System.getProperty(jvmPrefix+suffix);
                if (v != null && !properties.containsKey((jdbcPrefix+suffix).toLowerCase(Locale.ROOT))) {
                    options.add(jdbcPrefix+suffix+"="+encode(v));
                }
            }
        }
        options.add("preserveInstants=true");
        options.add("connectionTimeZone=UTC");
        options.add("forceConnectionTimeZoneToSession=true");
        return url.split("\\?", 2)[0] + "?" + String.join("&", options);
    }

    private static URI jdbcUri(String url) {
        URI uri;
        try {
            if (!url.startsWith("jdbc:mysql://")) throw new IllegalArgumentException();
            uri = URI.create(url.substring(5));
        } catch (RuntimeException e) {
            throw new IllegalStateException("Portal JDBC URL is not a single MySQL endpoint");
        }
        if (uri.getHost() == null || !TEST_HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT))) {
            throw new IllegalStateException("Portal JDBC host is outside the verified test instance");
        }
        if ((uri.getPort() != -1 && uri.getPort() != 3306) || !"/mateclaw".equals(uri.getRawPath())
                || uri.getRawUserInfo() != null || uri.getFragment() != null) {
            throw new IllegalStateException("Expected the test database mateclaw on port 3306");
        }
        return uri;
    }

    static List<String> tlsFiles(String url) {
        List<String> files = new ArrayList<>();
        for (String raw : jdbcUri(url).getRawQuery().split("&")) {
            String[] parts = raw.split("=",2);
            String name = decode(parts[0]).toLowerCase(Locale.ROOT);
            if (!Set.of("trustcertificatekeystoreurl","clientcertificatekeystoreurl","serverrsapublickeyfile").contains(name)
                    || parts.length != 2 || parts[1].isEmpty()) continue;
            String value = decode(parts[1]);
            Path path;
            try {
                if (name.equals("serverrsapublickeyfile")) path = Path.of(value);
                else {
                    URI uri = URI.create(value);
                    if (!"file".equalsIgnoreCase(uri.getScheme())) continue;
                    path = Path.of(uri);
                }
                if (!path.isAbsolute() || !path.equals(path.normalize())
                        || path.toString().chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException();
            } catch (RuntimeException e) {
                throw new IllegalStateException("Invalid portal TLS file path");
            }
            if (!files.contains(path.toString())) files.add(path.toString());
        }
        return files;
    }

    private static void exportPortalCa(String url) {
        Path expected = Path.of("/app/data/tls/ApsaraDB-CA-Chain.jks");
        Properties options = new Properties();
        for (String raw : jdbcUri(url).getRawQuery().split("&")) {
            String[] parts = raw.split("=", 2);
            if (parts.length == 2) options.setProperty(decode(parts[0]).toLowerCase(Locale.ROOT), decode(parts[1]));
        }
        try {
            String source = options.getProperty("trustcertificatekeystoreurl", "");
            if (!expected.equals(Path.of(URI.create(source)))) {
                throw new IllegalStateException("Expected the running portal's configured ApsaraDB trust store");
            }
            int maxBytes = 1024 * 1024;
            byte[] bytes;
            try (var input = Files.newInputStream(expected)) {
                bytes = input.readNBytes(maxBytes + 1);
            }
            if (bytes.length == 0 || bytes.length > maxBytes) {
                throw new IllegalStateException("Database CA file is empty or exceeds the Kubernetes ConfigMap limit");
            }
            KeyStore store = KeyStore.getInstance(options.getProperty("trustcertificatekeystoretype", "JKS"));
            String password = options.getProperty("trustcertificatekeystorepassword");
            store.load(new ByteArrayInputStream(bytes), password == null ? null : password.toCharArray());
            if (store.size() == 0) throw new IllegalStateException("Database trust store contains no certificates");
            for (var aliases = store.aliases(); aliases.hasMoreElements();) {
                String alias = aliases.nextElement();
                if (!store.isCertificateEntry(alias) || store.isKeyEntry(alias)) {
                    throw new IllegalStateException("Database trust store contains a key entry; certificate copy stopped");
                }
            }
            System.out.println(Base64.getEncoder().encodeToString(bytes));
        } catch (GeneralSecurityException | IOException | IllegalArgumentException e) {
            throw new IllegalStateException("Cannot read the portal's configured database trust store");
        }
    }

    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    private static String decode(String value) {
        try { return URLDecoder.decode(value, StandardCharsets.UTF_8); }
        catch (IllegalArgumentException e) { throw new IllegalStateException("Invalid encoding in portal JDBC options"); }
    }

    static void inspect(Connection c, String mode) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT DATABASE()")) {
            if (!r.next() || !"mateclaw".equals(r.getString(1))) throw new IllegalStateException("Connected schema is not mateclaw");
        }
        var matches = new TreeSet<String>();
        boolean history = false;
        try (Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SHOW FULL TABLES FROM mateclaw")) {
            while (r.next()) {
                String name = r.getString(1).toLowerCase(Locale.ROOT);
                if (TABLES.contains(name) || HISTORY.equals(name)) {
                    if (!"BASE TABLE".equalsIgnoreCase(r.getString(2))) {
                        throw new IllegalStateException("Reserved name already used by non-table: " + name);
                    }
                    if (HISTORY.equals(name)) history = true;
                    else matches.add(name);
                }
            }
        }
        if (!history && matches.isEmpty() && "check".equals(mode)) {
            System.out.println("SCHEMA_EMPTY");
            return;
        }
        if (!history || !matches.equals(TABLES)) {
            throw new IllegalStateException("Overlapping or incomplete r2 tables: " + matches);
        }
        var versions = new HashSet<String>();
        try (Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT version, type, success FROM " + HISTORY)) {
            while (r.next()) {
                String version = r.getString(1), type = r.getString(2);
                if (!r.getBoolean(3) || version == null || !versions.add(version)
                        || !("0".equals(version) ? "BASELINE" : "SQL").equals(type)) {
                    throw new IllegalStateException("Unexpected or unsuccessful r2 migration");
                }
            }
        }
        if (!versions.equals(Set.of("0","1","2","3","4","5","6"))) {
            throw new IllegalStateException("Expected baseline 0 and successful migrations V1 through V6");
        }
        System.out.println("SCHEMA_READY");
    }
}
