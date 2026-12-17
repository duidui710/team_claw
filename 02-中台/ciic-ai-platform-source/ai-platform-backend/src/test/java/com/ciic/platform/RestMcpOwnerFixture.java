package com.ciic.platform;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ConnectException;
import java.net.Socket;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;

/** Runs the production owner's listeners against the actual market reservation in the isolated database. */
final class RestMcpOwnerFixture implements AutoCloseable {
    private final RestMcpOwnerProcess.Running running;
    private final Packaged packaged;
    private final RestMcpDeploymentStore.Claimed claim;
    private final RestMcpOwnerAttestation.Endpoint issuer;
    private final RestMcpOwnerAttestation.Endpoint target;
    private final Set<String> peers;
    private final SSLContext observer;
    private final SSLContext gateway;
    private final RestMcpDeploymentStore store;

    static final String TARGET_NAME="target.rest-mcp.fixture.invalid";
    private final Path files;
    private final String ownerConfigDigest;
    private final RestMcpDeploymentWitness witness;

    RestMcpOwnerFixture(Path files, JdbcTemplate db, KeyVault vault, String job, String iface) throws Exception {
        this(files,db,vault,job,iface,0);
    }

    RestMcpOwnerFixture(Path files, JdbcTemplate db, KeyVault vault, String job, String iface, int requestedPort) throws Exception {
        this.files=files;
        var local = InetAddress.getByAddress(new byte[]{127,0,0,1});
        var pass = Files.writeString(files.resolve("fixture-pass"),"fixture-pass\n");
        var issuerName = "issuer.rest-mcp.fixture.invalid";
        var targetName = TARGET_NAME;
        var peerOne = "gateway-one.rest-mcp.fixture.invalid";
        var peerTwo = "gateway-two.rest-mcp.fixture.invalid";
        var observerName = "observer.rest-mcp.fixture.invalid";
        for (var name : List.of(issuerName,targetName,peerOne,peerTwo,observerName)) LegacyMcpPrivateHttpTest.keyStore(files,name);
        var issuerKeys = keys(files,issuerName);
        var targetKeys = keys(files,targetName);
        var gatewayOneKeys = keys(files,peerOne);
        var gatewayTwoKeys = keys(files,peerTwo);
        var observerKeys = keys(files,observerName);
        var inboundTrust = trust(files.resolve("owner-inbound.p12"),pass,gatewayOneKeys,gatewayTwoKeys,observerKeys);
        var businessTrust = trust(files.resolve("business-inbound.p12"),pass,issuerKeys);
        var issuerPin = LegacyMcpPrivateHttpTest.digest(issuerKeys);
        var targetPin = LegacyMcpPrivateHttpTest.digest(targetKeys);
        var observerPin = LegacyMcpPrivateHttpTest.digest(observerKeys);
        peers = Set.of(LegacyMcpPrivateHttpTest.digest(gatewayOneKeys), LegacyMcpPrivateHttpTest.digest(gatewayTwoKeys));
        observer = LegacyMcpPrivateHttpTest.tls(observerKeys,issuerKeys,targetKeys);
        gateway = LegacyMcpPrivateHttpTest.tls(gatewayOneKeys,issuerKeys,targetKeys);
        int first, second;
        try (var a = new ServerSocket(0,8,local); var b = new ServerSocket(requestedPort,8,local)) { first=a.getLocalPort(); second=b.getLocalPort(); }
        issuer = new RestMcpOwnerAttestation.Endpoint(issuerName+":"+first,local,issuerPin);
        target = new RestMcpOwnerAttestation.Endpoint(targetName+":"+second,local,targetPin);
        var issue = new RestMcpOwnerProcess.Listener("127.0.0.1",first,issuer.authority(),material(files,pass,issuerName),inboundTrust,issuerPin);
        var redeem = new RestMcpOwnerProcess.Listener("127.0.0.1",second,target.authority(),material(files,pass,targetName),inboundTrust,targetPin);
        store = new RestMcpDeploymentStore(db);
        claim = store.waiting(job,iface).orElseThrow();
        assertTrue(store.waiting(KeyVault.id("release"),iface).isEmpty());
        assertTrue(store.waiting(job,KeyVault.id("interface")).isEmpty());
        var credentials = Files.writeString(files.resolve("fixture-authorization"),"Bearer fixture-only\n");
        var tools = claim.request().enrollment().tools().stream().map(t -> new RestMcpOwnerProcess.Tool(t.ingress(),t.sourceId(),
            t.businessOrigin(),"127.0.0.1",businessTrust,null,t.fixedAuthorization()?credentials.toString():null)).toList();
        var changed = new RestMcpOwnerProcess.Listener("127.0.0.1",second,target.authority(),material(files,pass,targetName),inboundTrust,issuerPin);
        assertThrows(IOException.class, () -> RestMcpOwnerProcess.start(new RestMcpOwnerProcess.Config(job,iface,"gateway.fixture.invalid",
            "/issue",issue,changed,peers,observerPin,tools,null,null,null),"0".repeat(64),db,vault,null));
        var standalone = System.getenv("BOUNDARY_REST_PACKAGED_OWNER_WORK");
        Path work = null;
        LegacyMcpOwnerProcess.Database database = null;
        String vaultFile = null, fingerprintFile = null;
        if (standalone != null) {
            assertTrue(standalone.matches("/private/tmp/nb-rest-packaged-owner-[A-Za-z0-9_]+"));
            work = Path.of(standalone);
            String url = CapabilityDatabaseTest.disposableEndpoint().getUrl();
            var dbUri = java.net.URI.create(url.substring("jdbc:".length()));
            String schema = dbUri.getPath().substring(1);
            database = new LegacyMcpOwnerProcess.Database("localhost",dbUri.getPort(),schema,"mcp_fixture_read",
                work.resolve("owner-db-password").toString(),work.resolve("mysql-trust.p12").toString(),pass.toString());
            // The synthetic CapabilityDatabaseTest uses these fixture-only values.
            vaultFile = Files.writeString(files.resolve("fixture-vault-key"),"a".repeat(64)+"\n").toString();
            fingerprintFile = Files.writeString(files.resolve("fixture-fingerprint-key"),"b".repeat(64)+"\n").toString();
        }
        var config = new RestMcpOwnerProcess.Config(job,iface,"gateway.fixture.invalid","/issue",issue,redeem,peers,observerPin,tools,
            database,vaultFile,fingerprintFile);
        var bytes = CapabilityModels.encode(config).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var conf = Files.write(files.resolve("private-owner.json"),bytes);
        assertThrows(IOException.class,() -> RestMcpOwnerProcess.config(conf.toString(),"0".repeat(64)));
        var witnessProfile=new RestMcpDeploymentWitness.Profile(files.toString(),material(files,pass,observerName),
            trust(files.resolve("observer-inbound.p12"),pass,issuerKeys,targetKeys));
        var profile=Files.writeString(files.resolve("market-witness.json"),CapabilityModels.encode(witnessProfile));
        witness=new RestMcpDeploymentWitness(profile.toString(),CallContents.sha(Files.readAllBytes(profile)));
        registerTarget(targetPin);
        var configPin = CallContents.sha(bytes);
        ownerConfigDigest = configPin;
        if (work == null) {
            packaged = null;
            running = RestMcpOwnerProcess.start(RestMcpOwnerProcess.config(conf.toString(),configPin),configPin,db,vault,null);
        } else {
            running = null;
            packaged = new Packaged(work,conf,configPin);
            Files.createFile(work.resolve("sql-schema-ready"));
            await(() -> Files.isRegularFile(packaged.work.resolve("read-grants-ready")), Duration.ofSeconds(30));
            try {
                packaged.startAndWait();
                var firstGeneration = attest();
                Files.createFile(work.resolve("isolated-owner-mtls-attested"));
                packaged.stop();
                requireClosedPorts();
                packaged.startAndWait();
                var replacement = attest();
                assertEquals(firstGeneration.manifestDigest(),replacement.manifestDigest());
                assertNotEquals(firstGeneration.generation(),replacement.generation());
                assertFalse(store.admitted(claim,replacement.generation()));
                Files.createFile(work.resolve("wait-restart-fresh-unadmitted-generation"));
            } catch (Exception | AssertionError failure) {
                try { packaged.stop(); } catch (Exception | AssertionError cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        }
    }

    void verifyWaiting() throws Exception {
        var attested = attest();
        assertEquals(claim.request().jobId(),attested.jobId());
        assertEquals(claim.manifestDigest(),attested.manifestDigest());
        assertEquals(peers,attested.gatewayPins());
        assertFalse(store.admitted(claim,attested.generation()));
        assertThrows(IOException.class, () -> RestMcpOwnerAttestation.verify(claim,gateway,issuer,target,peers));
        assertThrows(IOException.class, () -> RestMcpOwnerAttestation.verify(claim,observer,issuer,
            new RestMcpOwnerAttestation.Endpoint(target.authority(),target.ip(),"9".repeat(64)),peers));
        assertThrows(IOException.class, () -> RestMcpOwnerAttestation.verify(new RestMcpDeploymentStore.Claimed(claim.request(),"0".repeat(64)),
            observer,issuer,target,peers));
        assertThrows(IOException.class, () -> RestMcpOwnerAttestation.verify(claim,observer,target,issuer,peers));
        assertEquals(attested,attest()); // New challenges, same live generation while waiting.
    }

    void verifyCancelled() throws Exception {
        assertTrue(store.waiting(claim.request().jobId(),claim.request().enrollment().release().interfaceId()).isEmpty());
        assertThrows(IOException.class,this::attest);
    }

    RestMcpDeploymentWitness witness() { return witness; }
    RestMcpDeploymentStore.Claimed claim() { return claim; }
    void registerTarget(String pin) throws IOException { registerTarget(pin,null); }

    void registerTarget(String pin, RestMcpDeploymentWitness.Cluster cluster) throws IOException {
        var release=claim.request().enrollment().release();
        var reg=new RestMcpDeploymentWitness.Registration(
            new RestMcpDeploymentWitness.Listener(issuer.authority(),issuer.ip().getHostAddress(),issuer.leafPin()),
            new RestMcpDeploymentWitness.Listener(target.authority(),target.ip().getHostAddress(),pin==null?target.leafPin():pin),peers,cluster);
        Files.writeString(files.resolve(claim.request().jobId()+"."+release.interfaceId()+".json"),CapabilityModels.encode(reg));
    }

    RestMcpOwnerAttestation.Verified attest() throws IOException {
        return RestMcpOwnerAttestation.verify(claim,observer,issuer,target,peers);
    }

    private static KeyStore keys(Path files, String name) throws Exception {
        return LegacyMcpPrivateHttpTest.readKeyStore(files.resolve(name+".p12"));
    }

    private static RestMcpOwnerProcess.Store material(Path files,Path pass,String name) {
        return new RestMcpOwnerProcess.Store(files.resolve(name+".p12").toString(),pass.toString());
    }

    private static RestMcpOwnerProcess.Store trust(Path file,Path pass,KeyStore... entries) throws Exception {
        var temp = KeyStore.getInstance("PKCS12");
        temp.load(null,null);
        for (int i=0;i<entries.length;i++) temp.setCertificateEntry("pin"+i,entries[i].getCertificate("fixture"));
        try (var out=Files.newOutputStream(file)) { temp.store(out,"fixture-pass".toCharArray()); }
        return new RestMcpOwnerProcess.Store(file.toString(),pass.toString());
    }

    void observePublishedRestart(JdbcTemplate db, KeyVault vault, String actor) throws Exception {
        if (packaged == null) return;
        var job = claim.request().jobId();
        var iface = claim.request().enrollment().release().interfaceId();
        assertTrue(store.waiting(job,iface).isEmpty());
        if ("true".equals(System.getenv("BOUNDARY_REST_EXPECT_COMMITTED_RECOVERY"))) {
            var scope = claim.request().enrollment().release();
            var app = KeyVault.id("app");
            var credential = KeyVault.id("credential");
            var grant = KeyVault.id("grant");
            var key = vault.generate();
            db.update("INSERT INTO application(id,owner_id,name,current_credential_id) VALUES(?,?,?,?)",app,actor,"Disposable REST owner",credential);
            db.update("INSERT INTO credential(id,app_id,fingerprint,encrypted_value,state,generation) VALUES(?,?,?,?,'ACTIVE',1)",
                credential,app,vault.fingerprint(key),vault.encrypt(key,credential));
            db.update("INSERT INTO capability_grant(id,app_id,capability_id,scope_json,state) VALUES(?,?,?,?,'ACTIVE')",
                grant,app,scope.capabilityId(),CapabilityModels.encode(List.of(iface)));
            var firstTool = claim.request().enrollment().tools().getFirst();
            var oldProof = issue(key,firstTool,200);
            packaged.stop();
            requireClosedPorts();
            var recovery = store.recover(job,iface,ownerConfigDigest).orElseThrow();
            assertEquals(claim,recovery.claim());
            assertTrue(store.admitted(claim,recovery.generation()));
            // Same parsed settings, different bytes, correctly re-pinned for the executable;
            // only the committed deployment's separate recovery pin should reject these bytes.
            var changed = packaged.work.resolve("changed-owner.json");
            var bytes = Files.readString(packaged.config)+"\n";
            Files.writeString(changed,bytes);
            var newPin = CallContents.sha(Files.readAllBytes(changed));
            assertEquals(RestMcpOwnerProcess.config(packaged.config.toString(),ownerConfigDigest),
                RestMcpOwnerProcess.config(changed.toString(),newPin));
            assertTrue(store.recover(job,iface,newPin).isEmpty());
            packaged.launch(changed,newPin);
            assertRejectedStartup();
            Files.createFile(packaged.work.resolve("changed-owner-config-rejected"));
            packaged.startAndWait();
            requireOpenPorts();
            assertTrue(store.admitted(claim,recovery.generation()));
            assertThrows(IOException.class,this::attest,"recovery must not offer a pending publication receipt");
            Files.createFile(packaged.work.resolve("committed-owner-restart-open"));
            assertEquals(403,redeem(firstTool,oldProof));
            issue(null,firstTool,403);
            String fresh = null;
            for (var tool : claim.request().enrollment().tools()) {
                var proof = issue(key,tool,200);
                if (tool.equals(firstTool)) fresh = proof;
            }
            assertNotNull(fresh);
            assertEquals(1,db.update("UPDATE capability_grant SET state='REVOKED' WHERE id=?",grant));
            assertEquals(403,redeem(firstTool,fresh));
            issue(key,firstTool,403);
            Files.createFile(packaged.work.resolve("committed-key-proof-and-revocation"));
        } else {
            packaged.stop();
            requireClosedPorts();
            // Characterize the old immutable candidate, not the desired behavior.
            packaged.launch();
            assertRejectedStartup();
            Files.createFile(packaged.work.resolve("published-owner-restart-rejected"));
        }
    }

    private String issue(String key, RestMcpDeploymentBindings.Tool tool, int status) throws IOException {
        var headers = new java.util.HashMap<>(Map.of("Host",issuer.authority(),"X-Forwarded-Host","gateway.fixture.invalid",
            "X-Forwarded-Uri",claim.request().publicPath(),"X-Forwarded-Proto","https","X-Forwarded-Method","POST"));
        if (key != null) headers.put("Authorization","Bearer "+key);
        var rpc = CapabilityModels.encode(Map.of("jsonrpc","2.0","id",1,"method","tools/call",
            "params",Map.of("name",tool.wireName(),"arguments",Map.of())));
        try (var reply = LegacyMcpPrivateHttpTest.send(gateway,address(issuer),authority(issuer).getHost(),"POST","/issue",headers,rpc)) {
            assertEquals(status,reply.status());
            var proof = reply.headers().get(RestMcpGuardedCall.PROOF_HEADER.toLowerCase(Locale.ROOT));
            if (status==200) assertTrue(proof!=null && proof.matches("[0-9a-f]{64}"));
            else assertNull(proof);
            return proof;
        }
    }

    private int redeem(RestMcpDeploymentBindings.Tool tool, String proof) throws IOException {
        try (var reply = LegacyMcpPrivateHttpTest.send(gateway,address(target),authority(target).getHost(),"POST","/redeem/"+tool.ingress(),
            Map.of("Host",target.authority(),RestMcpGuardedCall.PROOF_HEADER,proof),"{}")) { return reply.status(); }
    }

    private static InetSocketAddress address(RestMcpOwnerAttestation.Endpoint endpoint) {
        return new InetSocketAddress(endpoint.ip(),authority(endpoint).getPort());
    }

    private static java.net.URI authority(RestMcpOwnerAttestation.Endpoint endpoint) {
        return java.net.URI.create("https://"+endpoint.authority());
    }

    private void assertRejectedStartup() throws Exception {
        assertTrue(packaged.process.waitFor(12,TimeUnit.SECONDS),"candidate unexpectedly remains running after restart");
        assertNotEquals(0,packaged.process.exitValue());
        assertTrue(Files.readString(packaged.log).contains("Private REST MCP owner configuration or deployment is invalid"));
        requireClosedPorts();
    }

    private void requireOpenPorts() throws IOException {
        for (var endpoint : List.of(issuer,target)) {
            var port=Integer.parseInt(endpoint.authority().substring(endpoint.authority().lastIndexOf(':')+1));
            try (var connection = new Socket()) {
                connection.connect(new InetSocketAddress(endpoint.ip(),port),1000);
            }
        }
    }

    private void requireClosedPorts() throws IOException {
        for (var endpoint : List.of(issuer,target)) {
            var port=Integer.parseInt(endpoint.authority().substring(endpoint.authority().lastIndexOf(':')+1));
            try (var connection = new Socket()) {
                assertThrows(ConnectException.class, () -> connection.connect(new InetSocketAddress(endpoint.ip(),port),1000));
            }
        }
    }

    private static void await(java.util.function.BooleanSupplier condition, Duration limit) throws InterruptedException {
        long end = System.nanoTime()+limit.toNanos();
        while (System.nanoTime()<end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(100);
        }
        fail("Packaged REST MCP fixture did not become ready at this stage");
    }

    private static final class Packaged {
        private final Path work, config;
        private final String configPin;
        private Process process;
        private int launches;
        private Path log;

        Packaged(Path work, Path config, String configPin) {
            this.work=work;
            this.config=config;
            this.configPin=configPin;
        }

        void launch() throws Exception { launch(config,configPin); }

        void launch(Path settings, String pin) throws Exception {
            assertTrue(process==null || !process.isAlive());
            var owner = new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-XX:ActiveProcessorCount=2","-Djava.net.preferIPv4Stack=true","-jar",work.resolve("backend.jar").toString(),
                RestMcpOwnerProcess.MODE,settings.toString());
            owner.environment().clear();
            owner.environment().put("PLATFORM_REST_MCP_OWNER_JAR_SHA256",Files.readString(work.resolve("backend.sha256")).strip());
            owner.environment().put("PLATFORM_REST_MCP_OWNER_CONFIG_SHA256",pin);
            log=work.resolve("owner-"+(++launches)+".log");
            process=owner.redirectErrorStream(true).redirectOutput(log.toFile()).start();
        }

        void startAndWait() throws Exception {
            launch();
            await(() -> {
                assertTrue(process.isAlive(),"Frozen REST MCP owner exited before ready");
                try { return Files.readString(log).contains("Private REST MCP listeners started; public traffic is not admitted by startup"); }
                catch (IOException unavailable) { return false; }
            },Duration.ofSeconds(15));
        }

        void stop() throws InterruptedException {
            if (process == null || !process.isAlive()) return;
            process.destroy();
            if (!process.waitFor(8,TimeUnit.SECONDS)) {
                process.destroyForcibly();
                assertTrue(process.waitFor(4,TimeUnit.SECONDS),"Frozen REST MCP owner did not exit");
                fail("Frozen REST MCP owner did not shut down gracefully");
            }
        }
    }

    @Override public void close() throws Exception {
        if (running != null) running.close();
        if (packaged != null) {
            packaged.stop();
            requireClosedPorts();
            Files.createFile(packaged.work.resolve("both-listeners-closed"));
        }
    }
}
