package com.ciic.platform;

import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Explicit standalone owner for one market aggregate and one immutable deployment generation. */
final class RestMcpOwnerProcess {
    static final String MODE = "--rest-mcp-owner";
    private static final String INVALID = "Private REST MCP owner configuration or deployment is invalid";
    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
        DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).build();

    record Store(String file, String passwordFile) { }
    record Listener(String bindIp, int port, String authority, Store identity, Store clientTrust, String leafSha256) { }
    record Tool(String ingress, String sourceId, String origin, String address, Store trust, Store clientIdentity,
                String authorizationFile) { }
    record Config(String jobId, String interfaceId, String publicAuthority, String issuePath, Listener issuer, Listener target,
                  Set<String> gatewayPins, String observerPin, List<Tool> tools, LegacyMcpOwnerProcess.Database database,
                  String vaultKeyFile, String fingerprintKeyFile) { }
    record Receipt(String listener, String nonce, String jobId, String interfaceId, String configurationDigest,
                   String manifestDigest, String generation, String ownerConfigDigest, String issuerPin, String targetPin,
                   Set<String> gatewayPins, String issuePath) { }
    private record Inbound(RestMcpPrivateHttp.Listener listener, String pin) { }

    static void run(String[] args) {
        if (args.length != 2 || !MODE.equals(args[0])) throw new IllegalStateException(INVALID);
        try {
            LegacyMcpOwnerProcess.verifyExecutable(System.getenv("PLATFORM_REST_MCP_OWNER_JAR_SHA256"), System.getProperty("java.class.path"));
            var configDigest = System.getenv("PLATFORM_REST_MCP_OWNER_CONFIG_SHA256");
            var cfg = config(args[1], configDigest);
            var settings = LegacyMcpOwnerProcess.database(cfg.database());
            settings.setPoolName("rest-mcp-owner-read");
            var vault = new KeyVault(LegacyMcpOwnerProcess.secret(cfg.vaultKeyFile()), LegacyMcpOwnerProcess.secret(cfg.fingerprintKeyFile()));
            System.setProperty("jdk.httpserver.maxConnections", "72");
            System.setProperty("sun.net.httpserver.maxReqHeaders", "48");
            System.setProperty("sun.net.httpserver.maxReqHeaderSize", "16384");
            System.setProperty("sun.net.httpserver.maxReqTime", "8");
            System.setProperty("sun.net.httpserver.maxRspTime", "18");
            try (var pool = new HikariDataSource(settings)) {
                var db = new JdbcTemplate(pool);
                db.setQueryTimeout(3);
                try (var running = start(cfg, configDigest, db, vault, System.getenv("PLATFORM_REST_MCP_OWNER_POD_IP"))) {
                    var hook = new Thread(running::close, "rest-mcp-owner-shutdown");
                    Runtime.getRuntime().addShutdownHook(hook);
                    try {
                        System.out.println("Private REST MCP listeners started; public traffic is not admitted by startup");
                        new CountDownLatch(1).await();
                    } finally {
                        try { Runtime.getRuntime().removeShutdownHook(hook); }
                        catch (IllegalStateException shuttingDown) { /* process shutdown */ }
                    }
                }
            }
        } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
        catch (IOException | RuntimeException failed) { throw new IllegalStateException(INVALID); }
    }

    static Config config(String file, String expected) throws IOException {
        if (!isPin(expected)) throw invalid();
        byte[] bytes = LegacyMcpOwnerProcess.read(file, 256 * 1024);
        try {
            if (!expected.equals(CallContents.sha(bytes))) throw invalid();
            var cfg = JSON.readValue(bytes, Config.class);
            if (cfg == null) throw invalid();
            return cfg;
        } catch (RuntimeException malformed) { throw invalid(); }
        finally { Arrays.fill(bytes, (byte) 0); }
    }

    static Running start(Config cfg, String configDigest, JdbcTemplate db, KeyVault vault, String podIp) throws IOException {
        var clients = new HashMap<String,RestMcpBusinessHttps>();
        try {
            if (!isPin(configDigest)) throw invalid();
            var store = new RestMcpDeploymentStore(db);
            var waiting = store.waiting(cfg.jobId(), cfg.interfaceId());
            var recovered = waiting.isPresent() ? Optional.<RestMcpDeploymentStore.Recovery>empty()
                : store.recover(cfg.jobId(), cfg.interfaceId(), configDigest);
            var claim = waiting.orElseGet(() -> recovered.map(RestMcpDeploymentStore.Recovery::claim).orElse(null));
            if (claim == null) throw invalid();
            var request = claim.request();
            var enrollment = request.enrollment();
            var scope = enrollment.release();
            var mount = new RestMcpCommittedAccess.Mount(scope.capabilityId(), scope.revisionId(), scope.interfaceId(),
                request.publicPath(), scope.entryIngress());
            if (!isPin(cfg.observerPin()) || cfg.gatewayPins() == null || cfg.gatewayPins().isEmpty() || cfg.gatewayPins().size() > 16
                || cfg.gatewayPins().stream().anyMatch(p -> !isPin(p) || p.equals(cfg.observerPin()))
                || !LegacyMcpGuardedExchange.authority(cfg.publicAuthority()) || cfg.tools() == null
                || cfg.tools().size() != enrollment.tools().size()) throw invalid();
            var issuer = inbound(cfg.issuer(),podIp);
            var target = inbound(cfg.target(),podIp);
            if (issuer.pin().equals(target.pin()) || cfg.gatewayPins().contains(issuer.pin()) || cfg.gatewayPins().contains(target.pin())
                || cfg.observerPin().equals(issuer.pin()) || cfg.observerPin().equals(target.pin())) throw invalid();
            var localTools = new HashMap<String,Tool>();
            for (var tool : cfg.tools()) if (localTools.putIfAbsent(tool.ingress(),tool) != null) throw invalid();
            // This value fences the native binding, not an individual invocation of the executable.
            // Reattach only to an exact committed deployment; its in-memory proofs always start empty.
            var generation = recovered.map(RestMcpDeploymentStore.Recovery::generation).orElseGet(() -> {
                byte[] entropy = new byte[32];
                new SecureRandom().nextBytes(entropy);
                return HexFormat.of().formatHex(entropy);
            });
            var peers = new HashMap<String,RestMcpPrivateHttp.Registration>();
            var access = new RestMcpCommittedAccess(db,vault);
            for (var pin : cfg.gatewayPins()) {
                var frozen = RestMcpDeploymentBindings.frozen(enrollment,pin,cfg.target().authority(),generation);
                var guard = new RestMcpGuardedCall(access,mount,
                    decision -> store.admitted(claim,generation) ? frozen.read(decision) : Optional.empty(),pin);
                peers.put(pin,new RestMcpPrivateHttp.Registration(cfg.publicAuthority(),mount.path(),
                    enrollment.tools().getFirst().wireName(),guard));
            }
            for (var tool : enrollment.tools()) {
                var local = localTools.get(tool.ingress());
                if (local == null || !tool.sourceId().equals(local.sourceId()) || !tool.businessOrigin().equals(local.origin())
                    || tool.fixedAuthorization() != (local.authorizationFile() != null)) throw invalid();
                var upstream = new ArrayList<RestMcpBusinessHttps.Destination>();
                // Bind to the exact declared source and operator-owned address; no DNS fallback.
                var address = LegacyMcpOwnerProcess.bindAddress(local.address(),1,null).getAddress();
                var credential = local.authorizationFile() == null ? null : authorization(local.authorizationFile());
                for (var pin : cfg.gatewayPins()) {
                    var route = RestMcpDeploymentBindings.newBinding(pin,cfg.target().authority(),generation,tool);
                    upstream.add(new RestMcpBusinessHttps.Destination(route,tool.businessPath(),address,credential));
                }
                var tls = material(local.clientIdentity(), local.trust());
                clients.put(tool.ingress(),new RestMcpBusinessHttps(upstream,tls.context(),Duration.ofSeconds(6)));
            }
            var readiness = new RestMcpPrivateHttp.Readiness(cfg.observerPin(), cfg.target().authority(), (signer, nonce) -> {
                // Look up the exact reservation again, so cancel, drift and other jobs cannot obtain a late receipt.
                if (!store.pendingReceipt(cfg.jobId(),cfg.interfaceId()).filter(claim::equals).isPresent()) return null;
                return JSON.writeValueAsBytes(new Receipt(signer ? "issuer" : "target",nonce,request.jobId(),scope.interfaceId(),
                    scope.configurationDigest(),claim.manifestDigest(),generation,configDigest,issuer.pin(),target.pin(),new TreeSet<>(cfg.gatewayPins()),cfg.issuePath()));
            });
            var http = new RestMcpPrivateHttp(issuer.listener(), target.listener(), cfg.issuer().authority(), cfg.issuePath(), peers,
                (binding,uri,body) -> {
                    var client = clients.get(binding.ingress());
                    if (client == null) throw invalid();
                    return client.post(binding,uri,body);
                },null,readiness);
            return new Running(http, List.copyOf(clients.values()));
        } catch (IOException | RuntimeException e) {
            clients.values().forEach(RestMcpBusinessHttps::close);
            throw invalid();
        }
    }

    record Running(RestMcpPrivateHttp http, List<RestMcpBusinessHttps> clients) implements AutoCloseable {
        @Override public void close() {
            http.close();
            clients.forEach(RestMcpBusinessHttps::close);
        }
    }

    private static Inbound inbound(Listener listener, String podIp) throws IOException {
        if (!LegacyMcpGuardedExchange.authority(listener.authority()) || !isPin(listener.leafSha256()) || listener.identity() == null) throw invalid();
        InetSocketAddress bind = LegacyMcpOwnerProcess.bindAddress(listener.bindIp(),listener.port(),podIp);
        var tls = material(listener.identity(),listener.clientTrust());
        if (!listener.leafSha256().equals(tls.leafSha256())) throw invalid();
        return new Inbound(new RestMcpPrivateHttp.Listener(bind,tls.context()),tls.leafSha256());
    }

    static LegacyMcpOwnerTls.LeafTls material(Store identity, Store trust) throws IOException {
        char[] key = null, anchors = null;
        try {
            key = identity == null ? null : LegacyMcpOwnerProcess.secretChars(identity.passwordFile());
            anchors = LegacyMcpOwnerProcess.secretChars(trust.passwordFile());
            return LegacyMcpOwnerTls.ownerContext(identity == null ? null : new LegacyMcpOwnerTls.Store(LegacyMcpOwnerProcess.file(identity.file()),key),
                new LegacyMcpOwnerTls.Store(LegacyMcpOwnerProcess.file(trust.file()),anchors));
        } finally {
            if (key != null) Arrays.fill(key,'\0');
            if (anchors != null) Arrays.fill(anchors,'\0');
        }
    }

    private static String authorization(String file) throws IOException {
        byte[] bytes = LegacyMcpOwnerProcess.read(file,2049);
        try {
            int size = bytes.length - (bytes[bytes.length - 1] == '\n' ? 1 : 0);
            for (int i = 0; i < size; i++) if (bytes[i] < 0x20 || bytes[i] > 0x7e) throw invalid();
            return new String(bytes,0,size,StandardCharsets.US_ASCII);
        } finally { Arrays.fill(bytes,(byte)0); }
    }

    private static boolean isPin(String value) { return value != null && value.matches("[0-9a-f]{64}"); }
    private static IOException invalid() { return new IOException(INVALID); }
}
