package com.ciic.platform;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Explicit standalone mount owner. No Spring web server, migration, or job worker is started.
 * Infrastructure must supply exactly one owner for a mount and a dedicated SELECT-only SQL account. */
final class LegacyMcpOwnerProcess {
    static final String MODE = "--legacy-mcp-owner";
    static final String EXECUTABLE_PIN = "PLATFORM_LEGACY_OWNER_JAR_SHA256";
    private static final String CONFIG_PIN = "PLATFORM_LEGACY_OWNER_CONFIG_SHA256";
    private static final String POD_IP_ENV = "PLATFORM_LEGACY_OWNER_POD_IP";
    private static final String POD_IPV4 = "podIPv4";
    private static final String INVALID = "Legacy MCP owner configuration is missing or invalid";
    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
        DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).build();

    record Config(Mount mount, Listener signer, Listener target, Business business, Database database,
                  String vaultKeyFile, String fingerprintKeyFile, ProbeEnrollment releaseProbe,String targetWitnessPin) {
        Config(Mount mount, Listener signer, Listener target, Business business, Database database,
               String vaultKeyFile, String fingerprintKeyFile, ProbeEnrollment releaseProbe) {
            this(mount,signer,target,business,database,vaultKeyFile,fingerprintKeyFile,releaseProbe,null);
        }
        Config(Mount mount, Listener signer, Listener target, Business business, Database database,
               String vaultKeyFile, String fingerprintKeyFile) {
            this(mount,signer,target,business,database,vaultKeyFile,fingerprintKeyFile,null);
        }
    }
    record ProbeEnrollment(String workload, String signer, String target) { }
    record Mount(String capabilityId, String revisionId, String interfaceId, String publicPath, String publicAuthority,
                 String upstreamPrefix, String upstreamSsePath) { }
    record Listener(String bindIp, int port, String authority, String path, String identityFile,
                    String identityPasswordFile, String clientTrustFile, String clientTrustPasswordFile,
                    Set<String> gatewayPins) { }
    record Business(String origin, String bearerFile, String trustFile, String trustPasswordFile) { }
    record Database(String host, int port, String schema, String account, String passwordFile,
                    String trustFile, String trustPasswordFile) { }

    static void run(String[] args) {
        if (args.length != 2 || !MODE.equals(args[0]))
            throw new IllegalStateException("Legacy MCP private owner could not start");
        try {
            // Under java -jar the launcher sets one archive on java.class.path. There is no
            // independently configurable path that could point the check at an unused file.
            verifyExecutable(System.getenv(EXECUTABLE_PIN), System.getProperty("java.class.path"));
        } catch (IOException | RuntimeException failed) {
            throw new IllegalStateException("Legacy MCP private owner executable is missing or does not match its deployment pin");
        }
        try {
            String configPin=System.getenv(CONFIG_PIN);
            var configuration = configuration(args[1],configPin,System.getenv(POD_IP_ENV));
            var settings = settings(configuration);
            var enrollment=probeEnrollment(configuration,configPin);
            var vault = new KeyVault(secret(configuration.vaultKeyFile()), secret(configuration.fingerprintKeyFile()));
            String bearer = secret(configuration.business().bearerFile());
            if (!bearer.matches("[A-Za-z0-9_~+./=-]{20,2048}")) throw new IOException(INVALID);
            HikariConfig pool = database(configuration.database());
            // These properties are process-global; don't set them in the regular Market JVM.
            System.setProperty("jdk.httpserver.maxConnections", "64");
            System.setProperty("sun.net.httpserver.maxReqHeaders", "48");
            System.setProperty("sun.net.httpserver.maxReqHeaderSize", "16384");
            System.setProperty("sun.net.httpserver.maxReqTime", "8");
            System.setProperty("sun.net.httpserver.maxRspTime", "615");
            System.setProperty("sun.net.httpserver.idleInterval", "12");
            System.setProperty("sun.net.httpserver.timerMillis", "250");
            try (var primary = new HikariDataSource(pool);
                 var owner = LegacyMcpProtectedOwner.start(settings,primary,vault,bearer,enrollment,configuration.targetWitnessPin())) {
                var stop = new Thread(() -> { try { owner.close(); } finally { primary.close(); } }, "legacy-mcp-shutdown");
                Runtime.getRuntime().addShutdownHook(stop);
                try {
                    System.out.println("Legacy MCP private owner ready");
                    new CountDownLatch(1).await();
                } finally {
                    try { Runtime.getRuntime().removeShutdownHook(stop); }
                    catch (IllegalStateException shuttingDown) { /* Shutdown hook already owns cleanup. */ }
                }
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException failed) {
            // Do not propagate driver, material, filesystem, or request data into launcher logs.
            throw new IllegalStateException("Legacy MCP private owner could not start");
        }
    }

    static void verifyExecutable(String expected, String classPath) throws IOException {
        if (expected == null || !expected.matches("[0-9a-f]{64}") || classPath == null
            || !classPath.endsWith(".jar") || classPath.contains(File.pathSeparator)) throw new IOException(INVALID);
        var executable = Path.of(classPath).toAbsolutePath().normalize();
        if (!Files.isRegularFile(executable)) throw new IOException(INVALID);
        var digest = sha256();
        try (var archive = new DigestInputStream(Files.newInputStream(executable), digest)) {
            archive.transferTo(OutputStream.nullOutputStream());
        }
        if (!MessageDigest.isEqual(HexFormat.of().parseHex(expected), digest.digest())) throw new IOException(INVALID);
    }

    private static MessageDigest sha256() throws IOException {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException unavailable) { throw new IOException(INVALID); }
    }

    static Config configuration(String file, String expected, String podIp) throws IOException {
        byte[] raw = read(file, 16 * 1024);
        try {
            // Parse the exact bytes verified here. Do not re-open the projected file: a
            // replaced ConfigMap symlink could otherwise change between the read and the parse.
            if ((podIp != null || expected != null) && (expected == null || !expected.matches("[0-9a-f]{64}")
                    || !MessageDigest.isEqual(HexFormat.of().parseHex(expected), sha256().digest(raw))))
                throw new IOException(INVALID);
            var config = JSON.treeToValue(JSON.readTree(raw), Config.class);
            var signerUsesPod = config.signer() != null && POD_IPV4.equals(config.signer().bindIp());
            var targetUsesPod = config.target() != null && POD_IPV4.equals(config.target().bindIp());
            if (signerUsesPod != targetUsesPod || signerUsesPod != (podIp != null) || signerUsesPod && expected == null)
                throw new IOException(INVALID);
            return config;
        } catch (RuntimeException bad) { throw new IOException(INVALID); }
        finally { Arrays.fill(raw, (byte) 0); }
    }

    /** The config pin has already been verified against the loaded bytes. The three UIDs
     * are enrolled by deployment, independently of jobs, request headers and Market forms. */
    static LegacyMcpProtectedReleaseBinding.Owner probeEnrollment(Config config,String configPin) {
        var enrollment=config.releaseProbe();
        if (enrollment==null) return null;
        var mount=config.mount();
        return new LegacyMcpProtectedReleaseBinding.Owner(enrollment.workload(),configPin,
            new LegacyMcpProtectedReleaseBinding.Mount(mount.capabilityId(),mount.revisionId(),mount.interfaceId(),
                mount.publicPath(),mount.publicAuthority(),mount.upstreamPrefix(),mount.upstreamSsePath(),URI.create(config.business().origin())),
            probePeer(config.signer(),enrollment.signer()),probePeer(config.target(),enrollment.target()),
            config.signer().path(),config.target().path());
    }

    private static LegacyMcpProtectedReleaseBinding.Peer probePeer(Listener listener,String uid) {
        String[] parts=listener.authority().split("\\.",-1);
        if (parts.length!=5 || !"svc".equals(parts[2]) || !"cluster".equals(parts[3]) || !"local".equals(parts[4]))
            throw new IllegalArgumentException(INVALID);
        return new LegacyMcpProtectedReleaseBinding.Peer(parts[0],parts[1],uid,listener.port());
    }

    static LegacyMcpProtectedOwner.Settings settings(Config config) throws IOException {
        try {
            var m = config.mount();
            var mount = new LegacyMcpCommittedAccess.Mount(m.capabilityId(), m.revisionId(), m.interfaceId(), m.publicPath());
            var route = LegacyMcpRoute.read(m.publicPath(), m.upstreamPrefix(), m.upstreamSsePath()).orElseThrow();
            var s = config.signer();
            var t = config.target();
            var b = config.business();
            boolean podBind = POD_IPV4.equals(s.bindIp());
            if (podBind != POD_IPV4.equals(t.bindIp())) throw new IOException(INVALID);
            String podIp = podBind ? System.getenv(POD_IP_ENV) : null;
            var signerBind = bindAddress(s.bindIp(), s.port(), podIp);
            var targetBind = bindAddress(t.bindIp(), t.port(), podIp);
            var plan = new LegacyMcpGuardedExchange.Deployment(mount, route, m.publicAuthority(), t.authority(), t.path(),
                URI.create(b.origin()));
            var sp = new char[][]{secretChars(s.identityPasswordFile()), null, null, null, null};
            try {
                sp[1] = secretChars(s.clientTrustPasswordFile());
                sp[2] = secretChars(t.identityPasswordFile());
                sp[3] = secretChars(t.clientTrustPasswordFile());
                sp[4] = secretChars(b.trustPasswordFile());
                return LegacyMcpOwnerTls.prepare(plan, listener(s, signerBind, sp[0], sp[1]),
                    listener(t, targetBind, sp[2], sp[3]),
                    s.authority(), s.path(), new LegacyMcpOwnerTls.Store(file(b.trustFile()), sp[4]));
            } finally {
                for (char[] password : sp) if (password != null) Arrays.fill(password, '\0');
            }
        } catch (IOException | RuntimeException bad) { throw new IOException(INVALID); }
    }

    // In Kubernetes the immutable configuration asks for the instance's own IPv4.
    // The renderer obtains it directly from status.podIP, not a hostname or user input.
    static InetSocketAddress bindAddress(String declaration, int port, String podIp) throws IOException {
        boolean podBind = POD_IPV4.equals(declaration);
        String ip = podBind ? podIp : declaration;
        if (ip == null || !ip.matches("[0-9]{1,3}(?:\\.[0-9]{1,3}){3}") || !port(port))
            throw new IOException(INVALID);
        var octets = ip.split("\\.");
        byte[] address = new byte[4];
        for (int i = 0; i < address.length; i++) {
            int value = Integer.parseInt(octets[i]);
            if (value > 255 || !Integer.toString(value).equals(octets[i])) throw new IOException(INVALID);
            address[i] = (byte) value;
        }
        var bound = InetAddress.getByAddress(address);
        if (bound.isAnyLocalAddress() || bound.isMulticastAddress() || (address[0] & 0xff) >= 240
            || podBind && (address[0] == 0 || bound.isLoopbackAddress() || bound.isLinkLocalAddress())) {
            throw new IOException(INVALID);
        }
        return new InetSocketAddress(bound, port);
    }

    private static LegacyMcpOwnerTls.Inbound listener(Listener listener, InetSocketAddress bind, char[] key, char[] trust)
            throws IOException {
        return new LegacyMcpOwnerTls.Inbound(bind, new LegacyMcpOwnerTls.Store(file(listener.identityFile()), key),
            new LegacyMcpOwnerTls.Store(file(listener.clientTrustFile()), trust), listener.gatewayPins());
    }

    static HikariConfig database(Database db) throws IOException {
        if (db == null || db.host() == null || db.host().length() > 253 || !db.host().matches(
            "[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*")
            || !port(db.port()) || db.schema() == null || !db.schema().matches("[a-zA-Z0-9_]{1,64}")
            || db.account() == null || !db.account().matches("[a-zA-Z0-9_]{1,32}") || "root".equalsIgnoreCase(db.account()))
            throw new IOException(INVALID);
        var config = new HikariConfig();
        config.setPoolName("legacy-mcp-committed-read");
        config.setJdbcUrl("jdbc:mysql://" + db.host() + ":" + db.port() + "/" + db.schema());
        config.setUsername(db.account());
        config.setPassword(secret(db.passwordFile()));
        config.setReadOnly(true);
        config.setAutoCommit(true);
        config.setMinimumIdle(0);
        config.setMaximumPoolSize(6);
        config.setConnectionTimeout(2400);
        config.setValidationTimeout(1600);
        config.setInitializationFailTimeout(1000);
        config.addDataSourceProperty("sslMode", "VERIFY_IDENTITY");
        config.addDataSourceProperty("fallbackToSystemTrustStore", "false");
        config.addDataSourceProperty("trustCertificateKeyStoreUrl", file(db.trustFile()).toUri().toASCIIString());
        config.addDataSourceProperty("trustCertificateKeyStoreType", "PKCS12");
        config.addDataSourceProperty("trustCertificateKeyStorePassword", secret(db.trustPasswordFile()));
        config.addDataSourceProperty("connectTimeout", "2000");
        config.addDataSourceProperty("socketTimeout", "3500");
        config.addDataSourceProperty("allowMultiQueries", "false");
        return config;
    }

    private static boolean port(int value) { return value > 0 && value <= 65535; }

    static Path file(String value) throws IOException {
        if (value == null) throw new IOException(INVALID);
        var path = Path.of(value);
        if (!path.isAbsolute() || !path.equals(path.normalize()) || !Files.isRegularFile(path)) throw new IOException(INVALID);
        return path;
    }

    static byte[] read(String file, int limit) throws IOException {
        try (var in = Files.newInputStream(file(file))) {
            byte[] raw = in.readNBytes(limit + 1);
            if (raw.length >= 1 && raw.length <= limit) return raw;
            Arrays.fill(raw, (byte) 0);
            throw new IOException(INVALID);
        }
    }

    static String secret(String file) throws IOException {
        char[] temporary = secretChars(file);
        try { return new String(temporary); }
        finally { Arrays.fill(temporary, '\0'); }
    }

    static char[] secretChars(String file) throws IOException {
        byte[] bytes = read(file, 2049);
        try {
            int size = bytes.length;
            if (bytes[size - 1] == '\n') size--;
            if (size < 1 || size > 2048) throw new IOException(INVALID);
            // Secret mounts use printable ASCII, optionally with one final LF. No implicit trim.
            for (int i = 0; i < size; i++) if (bytes[i] < 0x21 || bytes[i] > 0x7e) throw new IOException(INVALID);
            char[] result = new char[size];
            for (int i = 0; i < size; i++) result[i] = (char) bytes[i];
            return result;
        } finally { Arrays.fill(bytes, (byte) 0); }
    }

    private LegacyMcpOwnerProcess() { }
}
