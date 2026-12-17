package com.ciic.platform;

import static com.ciic.platform.LegacyMcpPrivateHttpTest.send;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.nio.file.StandardCopyOption;
import javax.net.ssl.TrustManagerFactory;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import tools.jackson.databind.json.JsonMapper;

/** Runs the frozen executable rather than instantiating its owner in the test JVM. */
final class LegacyMcpPackagedOwnerFixture {
    private static final String AUTH = "signer.fixture.invalid", TARGET = "target.fixture.invalid";
    private static final String PUBLIC = "public.fixture.invalid", AUTH_PATH = "/authorize", TARGET_PATH = "/target";
    private static final String PROOF = LegacyMcpGuardedExchange.PROOF_HEADER;
    private static final char[] P12 = "fixture-pass".toCharArray();

    static void verify(Path work, Path businessFiles, LegacyMcpSqlHttpFixture business,
            LegacyMcpCommittedAccess.Mount mount, LegacyMcpRoute route, String key, Runnable revoke) throws Exception {
        assertEquals(work, work.toRealPath());
        Path signerDir = Files.createDirectory(work.resolve("signer"));
        Path targetDir = Files.createDirectory(work.resolve("target"));
        var signer = LegacyMcpPrivateHttpTest.fixtureTls(signerDir);
        var target = LegacyMcpPrivateHttpTest.fixtureTls(targetDir);
        var pass = secret(work, "p12-password", String.valueOf(P12));
        try (var a = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
             var b = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            var sql = new LegacyMcpOwnerProcess.Database("localhost", Integer.parseInt(System.getenv("BOUNDARY_OWNER_DB_PORT")),
                System.getenv("CAPTURE_TEST_USER"), "mcp_fixture_read", work.resolve("owner-db-password").toString(),
                work.resolve("mysql-trust.p12").toString(), pass);
            verifyWithConfig(work, business, route, key, revoke, signer, target, new LegacyMcpOwnerProcess.Config(
                new LegacyMcpOwnerProcess.Mount(mount.capabilityId(), mount.revisionId(), mount.interfaceId(), mount.path(),
                    PUBLIC, route.upstreamPrefix(), route.upstreamPrefix() + route.sseSuffix()),
                listener(signerDir, a.getLocalPort(), AUTH, AUTH_PATH, pass, signer.peerPin()),
                listener(targetDir, b.getLocalPort(), TARGET, TARGET_PATH, pass, target.peerPin()),
                new LegacyMcpOwnerProcess.Business(business.businessOrigin().toString(),
                    secret(work, "business-token", LegacyMcpSqlHttpFixture.businessToken()),
                    trust(businessFiles.resolve("localhost.p12"), work.resolve("business-trust.p12")), pass), sql,
                secret(work, "vault-key", "19".repeat(32)), secret(work, "fingerprint-key", "17".repeat(32))), a, b);
        }
    }

    static final class ProbeOrigin implements AutoCloseable {
        private static final String MESSAGE = "/upstream/messages?session_id=synthetic-";
        private final HttpsServer server;
        private final java.util.concurrent.ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
        private final Map<String,ArrayBlockingQueue<String>> streams = new java.util.concurrent.ConcurrentHashMap<>();
        final AtomicInteger opens=new AtomicInteger(), posts=new AtomicInteger(), rejected=new AtomicInteger();
        final Path identity;
        private volatile HeldPost hold;

        record HeldPost(String id,CountDownLatch entered,CountDownLatch release) implements AutoCloseable {
            @Override public void close(){release.countDown();}
        }
        HeldPost holdPost(String id) {
            assertNull(hold,"Only one isolated POST may be held");
            return hold=new HeldPost(id,new CountDownLatch(1),new CountDownLatch(1));
        }

        ProbeOrigin(Path folder) throws Exception {
            var tls=LegacyMcpPrivateHttpTest.fixtureTls(folder);
            identity=folder.resolve("localhost.p12");
            server=HttpsServer.create(address(0),0);
            server.setHttpsConfigurator(new HttpsConfigurator(tls.inbound()));
            server.setExecutor(workers);
            server.createContext("/",r->{
                try (r) {
                    var path=r.getRequestURI().toString();
                    if (!("Bearer "+LegacyMcpSqlHttpFixture.businessToken()).equals(r.getRequestHeaders().getFirst("Authorization"))
                            || r.getRequestHeaders().containsKey(PROOF)) {
                        rejected.incrementAndGet();r.sendResponseHeaders(403,-1);return;
                    }
                    if ("GET".equals(r.getRequestMethod()) && "/upstream/sse".equals(path)) {
                        var endpoint=MESSAGE+opens.incrementAndGet();
                        var inbox=new ArrayBlockingQueue<String>(2);
                        streams.put(endpoint,inbox);
                        try {
                            r.getResponseHeaders().set("Content-Type","text/event-stream");
                            r.sendResponseHeaders(200,0);
                            var out=r.getResponseBody();
                            out.write(("event: endpoint\ndata: "+endpoint+"\n\n").getBytes(StandardCharsets.UTF_8));out.flush();
                            for (String response; (response=inbox.poll(35,TimeUnit.SECONDS))!=null;) {
                                out.write(response.getBytes(StandardCharsets.UTF_8));out.flush();
                            }
                        } catch (InterruptedException closed) {
                            Thread.currentThread().interrupt();
                        } finally { streams.remove(endpoint,inbox); }
                        return;
                    }
                    if ("POST".equals(r.getRequestMethod())) {
                        posts.incrementAndGet();
                        var body=new String(r.getRequestBody().readNBytes(1025),StandardCharsets.UTF_8);
                        var inbox=streams.get(path);
                        var json=JsonMapper.builder().build().readTree(body);
                        var id=json.path("id").asString("");
                        if (inbox!=null && LegacyMcpProbeMessages.canonicalize(body.getBytes(StandardCharsets.UTF_8)).isPresent()) {
                            String result = switch(json.path("method").asString()) {
                                case "initialize" -> "{\"protocolVersion\":\""+LegacyMcpProbeMessages.VERSION
                                    +"\",\"capabilities\":{\"tools\":{}},\"serverInfo\":{\"name\":\"isolated-fixture\",\"version\":\"1\"}}";
                                case "tools/list" -> "{\"tools\":[]}";
                                default -> null;
                            };
                            var held=hold;
                            if (held!=null && held.id().equals(id)) {
                                held.entered().countDown();
                                try {
                                    r.sendResponseHeaders(held.release().await(5,TimeUnit.SECONDS)?202:504,-1);
                                } catch (InterruptedException closing) {Thread.currentThread().interrupt();}
                                return;
                            }
                            if (result==null || inbox.offer("event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":\""+id+"\",\"result\":"+result+"}\n\n")) {
                                r.sendResponseHeaders(202,-1);return;
                            }
                        }
                    }
                    rejected.incrementAndGet();r.sendResponseHeaders(400,-1);
                }
            });
            server.start();
        }
        URI origin() { return URI.create("https://localhost:"+server.getAddress().getPort()); }
        @Override public void close() { workers.shutdownNow();server.stop(0); }
    }

    record ProbeGrant(String jobId,String authorization,Runnable revoke) {
        @Override public String toString(){return "Isolated release probe grant";}
    }
    @FunctionalInterface interface ProbeSetup { ProbeGrant commit(LegacyMcpProtectedReleaseBinding.Owner enrolled) throws Exception; }
    private static String probeBody(String id) {
        return "{\"jsonrpc\":\"2.0\",\"id\":\""+id+"\",\"method\":\"tools/list\"}";
    }

    static void verifyReleaseProbe(Path work, ProbeOrigin origin, LegacyMcpOwnerProcess.Mount mount,
                                   ProbeSetup setup) throws Exception {
        assertEquals(work,work.toRealPath());
        var signerDir=Files.createDirectory(work.resolve("signer"));
        var targetDir=Files.createDirectory(work.resolve("target"));
        var signer=LegacyMcpPrivateHttpTest.fixtureTls(signerDir);
        var target=LegacyMcpPrivateHttpTest.fixtureTls(targetDir);
        var authHost="signer.fixture-market.svc.cluster.local";
        var targetHost="target.fixture-market.svc.cluster.local";
        var pass=secret(work,"p12-password",String.valueOf(P12));
        LegacyMcpOwnerProcess.Config cfg;
        Path config=work.resolve("probe.json");
        String configPin;
        ProbeGrant grant;
        try (var a=new ServerSocket(0,1,address(0).getAddress()); var b=new ServerSocket(0,1,address(0).getAddress())) {
            var sql=new LegacyMcpOwnerProcess.Database("localhost",Integer.parseInt(System.getenv("BOUNDARY_OWNER_DB_PORT")),
                System.getenv("CAPTURE_TEST_USER"),"mcp_fixture_read",work.resolve("owner-db-password").toString(),
                work.resolve("mysql-trust.p12").toString(),pass);
            cfg=new LegacyMcpOwnerProcess.Config(mount,
                listener(signerDir,a.getLocalPort(),authHost,AUTH_PATH,pass,signer.peerPin()),
                listener(targetDir,b.getLocalPort(),targetHost,TARGET_PATH,pass,target.peerPin()),
                new LegacyMcpOwnerProcess.Business(origin.origin().toString(),
                    secret(work,"business-token",LegacyMcpSqlHttpFixture.businessToken()),
                    trust(origin.identity,work.resolve("business-trust.p12")),pass),sql,
                secret(work,"vault-key","19".repeat(32)),secret(work,"fingerprint-key","17".repeat(32)),
                new LegacyMcpOwnerProcess.ProbeEnrollment(UUID.randomUUID().toString(),UUID.randomUUID().toString(),UUID.randomUUID().toString()));
            JsonMapper.builder().build().writeValue(config.toFile(),cfg);
            configPin=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(config)));
            mark(work,"sql-schema-ready");
            await(()->Files.isRegularFile(work.resolve("read-grants-ready")),25,"Probe reader grants not prepared");
            grant=setup.commit(LegacyMcpOwnerProcess.probeEnrollment(cfg,configPin));
        }
        var auth=address(cfg.signer().port());var dst=address(cfg.target().port());
        var publicPrefix="/mcp-servers/"+LegacyMcpRevision.previewName(grant.jobId());
        var privatePrefix=TARGET_PATH+publicPrefix.substring("/mcp-servers".length());
        var open=publicPrefix+"/sse"; var privateOpen=privatePrefix+"/sse";
        String rpcId=UUID.randomUUID().toString();
        var process=start(work,"probe",config,configPin);
        try {
            await(()->!process.isAlive() || log(work,"probe").contains("Legacy MCP private owner ready"),18,"Enrolled owner not ready");
            assertTrue(process.isAlive(),"Enrolled owner exited before serving requests");
            mark(work,"private-listeners-ready");
            assertThrows(IOException.class,()->{try(var ignored=probeAuthorize(target.gateway(),auth,authHost,"GET",open,grant.authorization())){}});
            try(var denied=probeAuthorize(signer.gateway(),auth,authHost,"GET",mount.publicPath()+"/sse",grant.authorization())) {
                assertEquals(403,denied.status());
            }
            try(var denied=probeAuthorize(signer.gateway(),auth,authHost,"GET",open,"Bearer "+LegacyMcpPrivateHttpTest.KEY)) {
                assertEquals(403,denied.status());
            }
            try(var denied=send(target.gateway(),dst,"GET",privateOpen,Map.of("Host",targetHost,"Authorization",grant.authorization()),null)) {
                assertEquals(403,denied.status());
            }
            assertEquals(0,origin.opens.get());
            mark(work,"probe-scope-isolated");
            try(var stream=send(target.gateway(),dst,"GET",privateOpen,probeHeaders(targetHost,grant,
                    probeProof(signer.gateway(),auth,authHost,"GET",open,grant)),null)) {
                var path=LegacyMcpSqlHttpFixture.publicMessage(stream,publicPrefix);
                var destination=privatePrefix+path.substring(publicPrefix.length());
                try(var reply=send(target.gateway(),dst,"POST",destination,probeHeaders(targetHost,grant,
                        probeProof(signer.gateway(),auth,authHost,"POST",path,grant)),probeBody(rpcId))) {
                    assertEquals(202,reply.status());
                }
                assertEquals("event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":\""+rpcId+"\",\"result\":{\"tools\":[]}}\n\n",stream.chunk());
                mark(work,"probe-committed-rpc");
                String outstanding=probeProof(signer.gateway(),auth,authHost,"POST",path,grant);
                mark(work,"probe-suspend-reader");
                await(()->Files.isRegularFile(work.resolve("probe-reader-suspended")),9,"Fixture SQL SELECT was not suspended");
                try(var denied=send(target.gateway(),dst,"POST",destination,probeHeaders(targetHost,grant,outstanding),probeBody(rpcId))) {
                    assertEquals(503,denied.status());
                }
                try(var denied=probeAuthorize(signer.gateway(),auth,authHost,"GET",open,grant.authorization())) {
                    assertEquals(503,denied.status());
                }
                LegacyMcpSqlHttpFixture.expectOrderlyEnd(stream);
                assertEquals(1,origin.opens.get());assertEquals(1,origin.posts.get());
                mark(work,"probe-state-unavailable-denied");
            }
            await(()->Files.isRegularFile(work.resolve("probe-reader-restored")),9,"Fixture SQL SELECT was not restored");
            try(var stream=send(target.gateway(),dst,"GET",privateOpen,probeHeaders(targetHost,grant,
                    probeProof(signer.gateway(),auth,authHost,"GET",open,grant)),null)) {
                var path=LegacyMcpSqlHttpFixture.publicMessage(stream,publicPrefix);
                var outstanding=probeProof(signer.gateway(),auth,authHost,"POST",path,grant);
                grant.revoke().run();
                try(var denied=send(target.gateway(),dst,"POST",privatePrefix+path.substring(publicPrefix.length()),
                        probeHeaders(targetHost,grant,outstanding),probeBody(rpcId))) { assertEquals(403,denied.status()); }
                try(var denied=probeAuthorize(signer.gateway(),auth,authHost,"GET",open,grant.authorization())) {
                    assertEquals(403,denied.status());
                }
                assertEquals("event: "+LegacyMcpProbeStreamEnd.EVENT+"\ndata: "+
                    LegacyMcpProbeStreamEnd.data(grant.authorization(),path)+"\n\n",stream.chunk());
                LegacyMcpSqlHttpFixture.expectOrderlyEnd(stream);
                assertEquals(2,origin.opens.get());assertEquals(1,origin.posts.get());assertEquals(0,origin.rejected.get());
                mark(work,"probe-committed-revocation");
            }
        } finally {stop(process);}
        assertThrows(IOException.class,()->{try(var ignored=probeAuthorize(signer.gateway(),auth,authHost,"GET",open,grant.authorization())){}});
        assertThrows(IOException.class,()->{try(var ignored=send(target.gateway(),dst,"GET",privateOpen,Map.of("Host",targetHost),null)){}});
        mark(work,"owner-shutdown-closed-both-listeners");
        var output=log(work,"probe");
        assertFalse(output.contains(grant.authorization().substring(7)) || output.contains(LegacyMcpSqlHttpFixture.businessToken())
            || output.contains(Files.readString(Path.of(cfg.database().passwordFile())).strip()) || output.contains(publicPrefix));
        mark(work,"process-log-private");
    }

    record ProjectedGrant(ProbeGrant preview,String attempt,Runnable cancelAndClaim) {
        @Override public String toString(){return "Isolated projected release permit";}
    }
    record ProjectedProbe(String prefix,Map<String,Object> projection,Runnable renew,
                          java.util.function.Function<String,ProjectedGrant> issue) {
        @Override public String toString(){return "Isolated projected release fixture";}
    }
    @FunctionalInterface interface ProjectionSetup {
        ProjectedProbe prepare(LegacyMcpProtectedReleaseBinding.Owner enrollment) throws Exception;
    }

    static void verifyProjectedGateway(Path work, ProbeOrigin origin, LegacyMcpOwnerProcess.Mount mount,
                                       ProjectionSetup setup) throws Exception {
        assertEquals(work,work.toRealPath());
        var pass=secret(work,"p12-password",String.valueOf(P12));
        var sql=new LegacyMcpOwnerProcess.Database("localhost",Integer.parseInt(System.getenv("BOUNDARY_OWNER_DB_PORT")),
            System.getenv("CAPTURE_TEST_USER"),"mcp_fixture_read",work.resolve("owner-db-password").toString(),
            work.resolve("mysql-trust.p12").toString(),pass);
        var s=stockListener(work,"signer",9450,Files.readString(work.resolve("packaged-signer-host")).strip(),"/private/authorize",pass);
        var t=stockListener(work,"target",8443,Files.readString(work.resolve("packaged-target-host")).strip(),"/fixture/protected",pass);
        var cfg=new LegacyMcpOwnerProcess.Config(mount,s,t,
            new LegacyMcpOwnerProcess.Business(origin.origin().toString(),secret(work,"business-token",LegacyMcpSqlHttpFixture.businessToken()),
                trust(origin.identity,work.resolve("business-trust.p12")),pass),sql,
            secret(work,"vault-key","19".repeat(32)),secret(work,"fingerprint-key","17".repeat(32)),
            new LegacyMcpOwnerProcess.ProbeEnrollment(UUID.randomUUID().toString(),
                Files.readString(work.resolve("signer-service-uid")).strip(),Files.readString(work.resolve("protected-service-uid")).strip()),
            Files.readString(work.resolve("packaged-target-witness-pin")).strip());
        var mapper=JsonMapper.builder().build();
        var config=Files.write(work.resolve("projected-owner.json"),mapper.writeValueAsBytes(cfg),java.nio.file.StandardOpenOption.CREATE_NEW);
        String pin=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(config)));
        mark(work,"sql-schema-ready");
        await(()->Files.isRegularFile(work.resolve("read-grants-ready")),30,"Probe SELECT grants not prepared");
        var child=start(work,"projected-owner",config,pin);
        try {
            await(()->!child.isAlive() || log(work,"projected-owner").contains("Legacy MCP private owner ready"),18,"Protected owner not ready");
            assertTrue(child.isAlive(),"Protected owner exited at startup");
            mark(work,"private-listeners-ready");
            var probe=setup.prepare(LegacyMcpOwnerProcess.probeEnrollment(cfg,pin));
            var witness=verifyDirectDefaultDenial(work,mount,t,probe);
            assertEquals(0,origin.opens.get());assertEquals(0,origin.posts.get());
            mark(work,"direct-target-denied-before-projection");
            var temporary=Files.write(work.resolve("projection.pending"),mapper.writeValueAsBytes(probe.projection()),
                java.nio.file.StandardOpenOption.CREATE_NEW);
            Files.move(temporary,work.resolve("projection.ready"),StandardCopyOption.ATOMIC_MOVE);
            var ready=work.resolve("projected-gateways-ready");
            for (int step=0;!Files.isRegularFile(ready) && step<24;step++) {
                probe.renew().run();
                for (int tick=0;tick<20 && !Files.isRegularFile(ready);tick++) Thread.sleep(250);
            }
            assertTrue(Files.isRegularFile(ready),"Exact stock gateway projection was not observed");
            var ports=Files.readAllLines(ready).stream().map(Integer::parseInt).toList();
            assertEquals(2,ports.size());assertNotEquals(ports.get(0),ports.get(1));
            assertTrue(ports.stream().allMatch(port->port>20000 && port<65536 && !Set.of(18091,18093,18761,18762).contains(port)));
            var trust=KeyStore.getInstance("PKCS12");trust.load(null,null);
            try(var input=Files.newInputStream(work.resolve("gateway.crt"))) {
                trust.setCertificateEntry("gateway",CertificateFactory.getInstance("X.509").generateCertificate(input));
            }
            var managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());managers.init(trust);
            var ingress=SSLContext.getInstance("TLS");ingress.init(null,managers.getTrustManagers(),null);
            probe.renew().run();
            String targetGeneration;
            try(var reply=send(witness,address(t.port()),t.authority(),"GET",
                    LegacyMcpPrivateHttp.WITNESS_ROOT+"generation",Map.of("Host",t.authority()),null)) {
                assertEquals(200,reply.status(),"Packaged target identity was not witnessed");
                targetGeneration=reply.headers().get(LegacyMcpPrivateHttp.GENERATION_HEADER.toLowerCase(Locale.ROOT));
                assertTrue(LegacyMcpPrivateHttp.validGeneration(targetGeneration),"Invalid packaged target identity");
            }
            var issued=probe.issue().apply(targetGeneration);
            var grant=issued.preview();
            mark(work,"database-permit-bound-to-private-target");
            mark(work,"database-permit-issued-after-gateway-readback");
            var endpoints=ports.stream().map(port->URI.create("https://127.0.0.1:"+port)).toList();
            var route=LegacyMcpRoute.read(probe.prefix(),mount.upstreamPrefix(),mount.upstreamSsePath()).orElseThrow();
            boolean drainOnly=Files.isRegularFile(work.resolve("verify-inflight-drain"));
            try(var transport=new LegacyMcpProtectedPreviewHttp(mount.publicAuthority(),endpoints,ingress)) {
                if (drainOnly) verifyProjectedDrain(work,origin,t,witness,targetGeneration,issued,endpoints,route,transport);
                else {
                    var verifier=new LegacyMcpProtectedPreviewProbe(transport,Duration.ofSeconds(28));
                    verifier.verify(endpoints,route,new LegacyMcpReleaseProbePermit.Permit(grant.authorization()),probe.renew(),()->{
                        assertEquals(2,origin.opens.get());assertEquals(6,origin.posts.get());assertEquals(0,origin.rejected.get());
                        try {
                            mark(work,"projected-cross-replica-rpc");
                            grant.revoke().run();
                            mark(work,"projected-sql-permit-revoked");
                        } catch (IOException e) { throw new java.io.UncheckedIOException(e); }
                        return true;
                    });
                }
            }
            if(!drainOnly) mark(work,"projected-committed-revocation");
            await(()->Files.isRegularFile(work.resolve("projected-retired")),70,"Isolated driver did not confirm final witnesses");
            assertEquals(2,origin.opens.get());assertEquals(drainOnly?1:6,origin.posts.get());assertEquals(0,origin.rejected.get());
            var output=log(work,"projected-owner");
            for(String privateValue:new String[]{grant.authorization().substring(7),LegacyMcpSqlHttpFixture.businessToken(),
                    Files.readString(Path.of(sql.passwordFile())).strip(),probe.prefix(),targetGeneration})
                assertFalse(output.contains(privateValue),"Executable emitted private fixture material");
            assertTrue(output.contains("Legacy MCP private owner ready"));
            mark(work,"projected-owner-log-private");
        } finally {stop(child);}
        for(var listener:java.util.List.of(s,t)) {
            assertThrows(IOException.class,()->{try(var socket=new java.net.Socket()) {socket.connect(address(listener.port()),500);}});
        }
        mark(work,"owner-shutdown-closed-both-listeners");
    }

    /** Only the frozen owner, its TLS SQL reader and two fixed stock ingress addresses participate.
     * The fixture never calls native deletion or completes market restoration in this mode. */
    private static void verifyProjectedDrain(Path work,ProbeOrigin origin,LegacyMcpOwnerProcess.Listener target,
            SSLContext witness,String generation,ProjectedGrant issued,java.util.List<URI> endpoints,
            LegacyMcpRoute route,LegacyMcpProtectedPreviewHttp transport) throws Exception {
        var grant=issued.preview();
        var auth=grant.authorization();
        var first=endpoints.getFirst();var second=endpoints.getLast();
        String drain=LegacyMcpPrivateHttp.WITNESS_ROOT+"drain/"+grant.jobId()+"/"+issued.attempt()+"/"+generation;
        assertEquals(409,drainStatus(witness,target,drain,generation),"Live permit must not certify recovery drain");
        try(var a=transport.send(first,route.publicSsePath(),auth,null);
            var b=transport.send(second,route.publicSsePath(),auth,null);
            var workers=Executors.newVirtualThreadPerTaskExecutor()) {
            assertEquals(200,a.status());assertEquals(200,b.status());
            var streamA=new LegacyMcpReadiness.Events(a.body());var streamB=new LegacyMcpReadiness.Events(b.body());
            String pathA=fixtureEndpoint(streamA,route),pathB=fixtureEndpoint(streamB,route);
            assertNotEquals(pathA,pathB);
            String id=UUID.randomUUID().toString();
            try (var held=origin.holdPost(id)) {
                var pending=workers.submit(()->{
                    try(var response=transport.send(second,pathA,auth,LegacyMcpProbeMessages.initialize(id))) {
                        return response.status();
                    }
                });
                assertTrue(held.entered().await(3,TimeUnit.SECONDS),"Cross-replica POST did not enter the business origin");
                mark(work,"drain-original-streams-and-post-admitted");
                issued.cancelAndClaim().run();
                mark(work,"drain-market-cancellation-claimed");
                assertEquals(409,drainStatus(witness,target,drain,generation));
                assertNull(streamA.nextOrEof(),"Cancellation must not look like successful preview withdrawal");
                assertNull(streamB.nextOrEof(),"Cancellation must end both original streams cleanly");
                assertFalse(pending.isDone(),"POST must still be pending when both original streams have ended");
                assertEquals(409,drainStatus(witness,target,drain,generation),"Pending POST must block recovery even after the streams ended");
                mark(work,"drain-post-blocks-after-both-streams-end");
                held.release().countDown();
                assertEquals(202,pending.get(5,TimeUnit.SECONDS));
            }
            await(()->drainStatus(witness,target,drain,generation)==200,4,"Original generation did not attest drain after POST completion");
            String wrong=drain.substring(0,drain.lastIndexOf('/')+1)+KeyVault.id("target");
            assertEquals(409,drainStatus(witness,target,wrong,generation),"A different generation must not attest drain");
            mark(work,"drain-original-generation-confirmed");
            for(var replica:endpoints) {
                try(var get=transport.send(replica,route.publicSsePath(),auth,null);
                    var pa=transport.send(replica,pathA,auth,LegacyMcpProbeMessages.initialize(UUID.randomUUID().toString()));
                    var pb=transport.send(replica,pathB,auth,LegacyMcpProbeMessages.initialize(UUID.randomUUID().toString()))) {
                    for(var response:java.util.List.of(get,pa,pb)) assertTrue(Set.of(401,403).contains(response.status()));
                }
            }
            assertEquals(2,origin.opens.get());assertEquals(1,origin.posts.get());assertEquals(0,origin.rejected.get());
            mark(work,"drain-new-traffic-rejected-on-both-replicas");
        }
    }

    private static String fixtureEndpoint(LegacyMcpReadiness.Events stream,LegacyMcpRoute route) throws IOException {
        var endpoint=stream.next();
        assertEquals("endpoint",endpoint.type());
        assertTrue(endpoint.data().matches(java.util.regex.Pattern.quote(route.publicPrefix()+"/messages?session_id=")+"[0-9a-f]{64}"));
        return endpoint.data();
    }

    private static int drainStatus(SSLContext witness,LegacyMcpOwnerProcess.Listener target,String path,String generation) throws IOException {
        try(var reply=send(witness,address(target.port()),target.authority(),"GET",path,Map.of("Host",target.authority()),null)) {
            if(reply.status()==200) assertEquals(generation,reply.headers().get(LegacyMcpPrivateHttp.GENERATION_HEADER.toLowerCase(Locale.ROOT)));
            else assertEquals(409,reply.status());
            return reply.status();
        }
    }

    private static LegacyMcpPrivateHttpTest.Reply probeAuthorize(SSLContext tls,InetSocketAddress addr,String host,
            String method,String path,String authorization) throws IOException {
        return send(tls,addr,"GET",AUTH_PATH,Map.of("Host",host,"X-Forwarded-Host",PUBLIC,"X-Forwarded-Proto","https",
            "X-Forwarded-Method",method,"X-Forwarded-Uri",path,"Authorization",authorization),null);
    }

    private static String probeProof(SSLContext tls,InetSocketAddress addr,String host,String method,String path,ProbeGrant grant) throws IOException {
        try(var reply=probeAuthorize(tls,addr,host,method,path,grant.authorization())) {
            assertEquals(200,reply.status());
            var proof=reply.headers().get(PROOF.toLowerCase(Locale.ROOT));
            assertNotNull(proof);return proof;
        }
    }

    private static Map<String,String> probeHeaders(String host,ProbeGrant grant,String proof) {
        return Map.of("Host",host,"Authorization",grant.authorization(),PROOF,proof);
    }

    // The two owner listener identities and two gateway client identities are provisioned independently.
    // No Maven-JVM listener accepts auth/protected traffic in lieu of the packaged process.
    static void verifyGateway(Path work, Path businessFiles, LegacyMcpSqlHttpFixture business,
            LegacyMcpCommittedAccess.Mount mount, LegacyMcpRoute route, String aKey, String bKey, Runnable revoke) throws Exception {
        assertEquals(work, work.toRealPath());
        final String publicHost = "higress-gateway";
        var pass = secret(work, "p12-password", String.valueOf(P12));
        var signerHost = Files.readString(work.resolve("packaged-signer-host")).strip();
        assertTrue(signerHost.matches("signer\\.legacy-mtls-[a-f0-9]{12}\\.higress-boundary\\.svc\\.cluster\\.local"));
        var sql = new LegacyMcpOwnerProcess.Database("localhost", Integer.parseInt(System.getenv("BOUNDARY_OWNER_DB_PORT")),
            System.getenv("CAPTURE_TEST_USER"), "mcp_fixture_read", work.resolve("owner-db-password").toString(),
            work.resolve("mysql-trust.p12").toString(), pass);
        int aPort, bPort;
        try (var a = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
             var b = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            aPort = a.getLocalPort(); bPort = b.getLocalPort();
            mark(work,"sql-schema-ready");
            await(() -> Files.isRegularFile(work.resolve("read-grants-ready")), 40, "Exact reader grants were not prepared");
        }
        var cfg = new LegacyMcpOwnerProcess.Config(new LegacyMcpOwnerProcess.Mount(mount.capabilityId(), mount.revisionId(),
            mount.interfaceId(), mount.path(), publicHost, route.upstreamPrefix(), route.upstreamPrefix()+route.sseSuffix()),
            stockListener(work,"signer",aPort,signerHost,"/__fixture_auth",pass),
            stockListener(work,"target",bPort,publicHost,route.publicPrefix(),pass),
            new LegacyMcpOwnerProcess.Business(business.businessOrigin().toString(),
                secret(work,"business-token",LegacyMcpSqlHttpFixture.businessToken()),
                trust(businessFiles.resolve("localhost.p12"), work.resolve("business-trust.p12")),pass), sql,
            secret(work,"vault-key","19".repeat(32)), secret(work,"fingerprint-key","17".repeat(32)));
        var child = launch(work,"stock-owner",cfg);
        try {
            await(() -> !child.isAlive() || log(work,"stock-owner").contains("Legacy MCP private owner ready"), 24,
                "Packaged owner did not reach readiness");
            assertTrue(child.isAlive(), "Packaged owner exited before serving requests");
            mark(work,"private-listeners-ready");
            Path pending = Files.writeString(work.resolve("java-ready.tmp"),route.publicPrefix()+"\n"+aPort+"\n"+bPort+"\n");
            Files.move(pending,work.resolve("java-ready"),StandardCopyOption.ATOMIC_MOVE);
            Path ready = work.resolve("java-gateways-ready");
            await(() -> Files.isRegularFile(ready), 90, "Both isolated gateways must be ready");
            var ports = Files.readAllLines(ready).stream().map(Integer::parseInt).toList();
            assertEquals(2,ports.size()); assertNotEquals(ports.getFirst(),ports.getLast());
            assertTrue(ports.stream().allMatch(p -> p>20000 && p<65536 && !Set.of(18091,18093,18761,18762).contains(p)));
            var trust = KeyStore.getInstance("PKCS12"); trust.load(null,null);
            try (var input = Files.newInputStream(work.resolve("gateway.crt"))) {
                trust.setCertificateEntry("ingress",CertificateFactory.getInstance("X.509").generateCertificate(input));
            }
            var managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()); managers.init(trust);
            var ingress = SSLContext.getInstance("TLS"); ingress.init(null,managers.getTrustManagers(),null);
            int first = ports.getFirst(), second = ports.getLast();
            try (var a = gateway(ingress,first,route.publicSsePath(),aKey,null);
                 var b = gateway(ingress,second,route.publicSsePath(),bKey,null)) {
                String pathA = LegacyMcpSqlHttpFixture.publicMessage(a,route.publicPrefix());
                String pathB = LegacyMcpSqlHttpFixture.publicMessage(b,route.publicPrefix());
                assertNotEquals(pathA,pathB);
                gatewayPost(ingress,second,pathA,aKey,11,202); LegacyMcpSqlHttpFixture.rpc(a,11);
                gatewayPost(ingress,first,pathB,bKey,22,202); LegacyMcpSqlHttpFixture.rpc(b,22);
                assertEquals(2,business.gets.get()); assertEquals(2,business.posts.get());
                mark(work,"packaged-cross-replica-rpc");
                await(() -> Files.isRegularFile(work.resolve("packaged-denial-start")),40,"Gateway counters not sampled");
                for (int port : ports) {
                    gatewayPost(ingress,port,pathB,aKey,31,403);
                    gatewayPost(ingress,port,pathA,bKey,32,403);
                }
                revoke.run();
                for (int port : ports) gatewayPost(ingress,port,pathA,aKey,33,403);
                assertEquals(2,business.gets.get()); assertEquals(2,business.posts.get());
                assertEquals(0,business.rejectedBusiness.get());
                mark(work,"packaged-denied-without-business");
                await(() -> Files.isRegularFile(work.resolve("packaged-denial-checked")),40,"Denial target delta not verified");
                gatewayPost(ingress,first,pathB,bKey,44,202); LegacyMcpSqlHttpFixture.rpc(b,44);
                assertEquals(3,business.posts.get()); assertEquals(0,business.rejectedBusiness.get());
                mark(work,"packaged-surviving-rpc");
            }
        } finally { stop(child); }
        for (int port : new int[]{aPort,bPort}) {
            assertThrows(IOException.class, () -> { try (var socket=new java.net.Socket()) { socket.connect(address(port),500); } });
        }
        mark(work,"owner-shutdown-closed-both-listeners");
        var output = log(work,"stock-owner");
        assertTrue(output.contains("Legacy MCP private owner ready"));
        for (String secret : new String[]{aKey,bKey,Files.readString(Path.of(sql.passwordFile())).strip(),LegacyMcpSqlHttpFixture.businessToken()})
            assertFalse(output.contains(secret),"Isolated process log contained private material");
        mark(work,"process-log-private");
    }

    private static LegacyMcpPrivateHttpTest.Reply gateway(SSLContext tls,int port,String path,String key,String body) throws IOException {
        return send(tls,address(port),"higress-gateway",body==null?"GET":"POST",path,
            Map.of("Host","higress-gateway","Authorization","Bearer "+key,"Accept","text/event-stream"),body);
    }

    private static void gatewayPost(SSLContext tls,int port,String path,String key,int id,int expected) throws IOException {
        try (var reply=gateway(tls,port,path,key,"{\"id\":"+id+"}")) {
            assertEquals(expected,reply.status());
            assertFalse(reply.headers().containsKey(PROOF.toLowerCase(Locale.ROOT)));
        }
    }

    private static SSLContext verifyDirectDefaultDenial(Path work,LegacyMcpOwnerProcess.Mount mount,
            LegacyMcpOwnerProcess.Listener target,ProjectedProbe probe) throws Exception {
        var route=LegacyMcpRoute.read(probe.prefix(),mount.upstreamPrefix(),mount.upstreamSsePath()).orElseThrow();
        var identity=KeyStore.getInstance("PKCS12");
        try(var file=Files.newInputStream(work.resolve("packaged-target-witness.p12"))){identity.load(file,P12);}
        var keys=javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm());
        keys.init(identity,P12);
        var trust=KeyStore.getInstance("PKCS12");
        try(var file=Files.newInputStream(work.resolve("packaged-target-trust.p12"))){trust.load(file,P12);}
        var managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());managers.init(trust);
        var witness=SSLContext.getInstance("TLS");witness.init(keys.getKeyManagers(),managers.getTrustManagers(),null);
        var noPeer=SSLContext.getInstance("TLS");noPeer.init(null,managers.getTrustManagers(),null);
        var dst=address(target.port());
        var headers=Map.of("Host",target.authority(),"Accept","text/event-stream");
        var formal=target.path()+route.sseSuffix();
        var internal=target.path()+"/"+probe.prefix().substring("/mcp-servers/".length())+route.sseSuffix();
        assertThrows(IOException.class,()->{try(var denied=send(noPeer,dst,target.authority(),"GET",formal,headers,null)){} });
        for(String path : new String[]{formal,internal}){
            try(var denied=send(witness,dst,target.authority(),"GET",path,headers,null)){
                assertEquals(403,denied.status());
                assertEquals("no-store",denied.headers().get("cache-control"));
                assertEquals("0",denied.headers().get("content-length"));
                assertFalse(denied.headers().containsKey(PROOF));
                assertFalse(denied.headers().containsKey("location"));
                assertFalse(denied.headers().containsKey("transfer-encoding"));
                assertEquals(-1,denied.input().read());
            }
        }
        return witness;
    }

    private static LegacyMcpOwnerProcess.Listener stockListener(Path work,String side,int port,String host,String path,String pass) throws IOException {
        var pins=new java.util.HashSet<String>();
        pins.add(Files.readString(work.resolve("packaged-"+side+"-pin")).strip());
        if(side.equals("target")&&Files.isRegularFile(work.resolve("packaged-target-witness-pin")))
            assertTrue(pins.add(Files.readString(work.resolve("packaged-target-witness-pin")).strip()));
        return new LegacyMcpOwnerProcess.Listener("127.0.0.1",port,host,path,work.resolve("packaged-"+side+"-listener.p12").toString(),pass,
            work.resolve("packaged-"+side+"-trust.p12").toString(),pass,Set.copyOf(pins));
    }

    private static void verifyWithConfig(Path work, LegacyMcpSqlHttpFixture business, LegacyMcpRoute route,
            String key, Runnable revoke, LegacyMcpPrivateHttpTest.FixtureTls signer,
            LegacyMcpPrivateHttpTest.FixtureTls target, LegacyMcpOwnerProcess.Config cfg,
            ServerSocket reservationA, ServerSocket reservationB) throws Exception {
        mark(work,"sql-schema-ready");
        await(() -> Files.isRegularFile(work.resolve("read-grants-ready")), 25, "Exact reader grants were not prepared");
        reservationA.close(); reservationB.close();
        var auth = address(cfg.signer().port());
        var dst = address(cfg.target().port());
        var good = launch(work, "good", cfg);
        try {
            await(() -> !good.isAlive() || log(work,"good").contains("Legacy MCP private owner ready"), 18,
                "Packaged owner did not reach readiness");
            assertTrue(good.isAlive(), "Packaged owner exited before serving requests");
            mark(work,"private-listeners-ready");
            assertThrows(IOException.class, () -> { try (var ignored = authorize(signer.noPeer(), auth, "GET", route.publicSsePath(), key)) { } });
            assertThrows(IOException.class, () -> { try (var ignored = authorize(target.gateway(), auth, "GET", route.publicSsePath(), key)) { } });
            try (var denied = send(target.gateway(), dst, "GET", TARGET_PATH+route.sseSuffix(),
                    Map.of("Host",TARGET,"Authorization","Bearer "+key), null)) {
                assertEquals(403, denied.status());
            }
            assertEquals(0, business.gets.get());
            mark(work,"mtls-and-proof-required");
            try (var stream = send(target.gateway(), dst, "GET", TARGET_PATH+route.sseSuffix(),
                    headers(key, proof(signer.gateway(),auth,"GET",route.publicSsePath(),key)), null)) {
                String message = LegacyMcpSqlHttpFixture.publicMessage(stream, route.publicPrefix());
                String messageTarget = TARGET_PATH + message.substring(route.publicPrefix().length());
                try (var reply = send(target.gateway(), dst, "POST", messageTarget,
                        headers(key,proof(signer.gateway(),auth,"POST",message,key)), "{\"id\":73}")) {
                    assertEquals(202,reply.status());
                }
                LegacyMcpSqlHttpFixture.rpc(stream,73);
                mark(work,"formal-rpc-read-after-start");
                String pending = proof(signer.gateway(),auth,"POST",message,key);
                revoke.run();
                try (var denied = send(target.gateway(), dst, "POST", messageTarget, headers(key,pending), "{\"id\":74}")) {
                    assertEquals(403,denied.status());
                }
                try (var denied = authorize(signer.gateway(),auth,"POST",message,key)) {
                    assertEquals(403,denied.status());
                    assertFalse(denied.headers().containsKey(PROOF.toLowerCase(Locale.ROOT)));
                }
                assertEquals(1,business.gets.get()); assertEquals(1,business.posts.get());
                assertEquals(0,business.rejectedBusiness.get());
                mark(work,"committed-revocation-no-business");
            }
        } finally { stop(good); }
        assertThrows(IOException.class, () -> { try (var ignored = authorize(signer.gateway(),auth,"GET",route.publicSsePath(),key)) { } });
        assertThrows(IOException.class, () -> { try (var ignored = send(target.gateway(),dst,"GET",TARGET_PATH,
             Map.of("Host",TARGET),null)) { } });
        mark(work,"owner-shutdown-closed-both-listeners");
        var sql = cfg.database();
        rejects(work,"mysql-san-mismatch",cfg,new LegacyMcpOwnerProcess.Database("127.0.0.1",sql.port(),sql.schema(),
            sql.account(),sql.passwordFile(),sql.trustFile(),sql.trustPasswordFile()), key);
        rejects(work,"mysql-ca-mismatch",cfg,new LegacyMcpOwnerProcess.Database(sql.host(),sql.port(),sql.schema(),
            sql.account(),sql.passwordFile(),cfg.business().trustFile(),sql.trustPasswordFile()), key);
        rejects(work,"mysql-missing-trust",cfg,new LegacyMcpOwnerProcess.Database(sql.host(),sql.port(),sql.schema(),
            sql.account(),sql.passwordFile(),work.resolve("missing.p12").toString(),sql.trustPasswordFile()), key);
        var goodLog = log(work,"good");
        for (var value : new String[]{key, Files.readString(Path.of(sql.passwordFile())).strip(), LegacyMcpSqlHttpFixture.businessToken()}) {
            assertFalse(goodLog.contains(value), "Isolated process log contained private material");
        }
        assertFalse(goodLog.contains("SpringApplication"));
        mark(work,"process-log-private");
    }

    private static void rejects(Path work, String scenario, LegacyMcpOwnerProcess.Config cfg,
            LegacyMcpOwnerProcess.Database wrong, String key) throws Exception {
        var process = launch(work, scenario, new LegacyMcpOwnerProcess.Config(cfg.mount(),cfg.signer(),cfg.target(),
            cfg.business(),wrong,cfg.vaultKeyFile(),cfg.fingerprintKeyFile()));
        try {
            assertTrue(process.waitFor(16,TimeUnit.SECONDS), "Invalid SQL trust did not fail closed: "+scenario);
            assertNotEquals(0,process.exitValue());
            var output = log(work,scenario);
            assertTrue(output.contains("Legacy MCP private owner could not start"));
            assertFalse(output.contains("Legacy MCP private owner ready"));
            assertFalse(output.contains(key));
            assertFalse(output.contains(Files.readString(Path.of(wrong.passwordFile())).strip()));
            mark(work,scenario);
        } finally { stop(process); }
    }

    private static Process launch(Path work, String tag, LegacyMcpOwnerProcess.Config cfg) throws Exception {
        Path config = work.resolve(tag+".json");
        JsonMapper.builder().build().writeValue(config.toFile(),cfg);
        return start(work,tag,config,null);
    }

    private static Process start(Path work,String tag,Path config,String configPin) throws IOException {
        var pb = new ProcessBuilder(System.getProperty("java.home")+"/bin/java","-XX:ActiveProcessorCount=2",
            "-Djava.net.preferIPv4Stack=true","-jar",work.resolve("backend.jar").toString(),LegacyMcpOwnerProcess.MODE,config.toString());
        pb.environment().clear();
        if (configPin!=null) pb.environment().put("PLATFORM_LEGACY_OWNER_CONFIG_SHA256",configPin);
        var pin = work.resolve("backend.sha256");
        if (Files.isRegularFile(pin)) pb.environment().put(LegacyMcpOwnerProcess.EXECUTABLE_PIN, Files.readString(pin).strip());
        return pb.redirectErrorStream(true).redirectOutput(work.resolve(tag+".log").toFile()).start();
    }

    private static void stop(Process p) throws Exception {
        if (!p.isAlive()) return;
        p.destroy();
        if (!p.waitFor(8,TimeUnit.SECONDS)) {
            p.destroyForcibly();
            assertTrue(p.waitFor(3,TimeUnit.SECONDS));
            fail("Private owner did not exit on graceful shutdown");
        }
    }

    private static LegacyMcpPrivateHttpTest.Reply authorize(SSLContext tls, InetSocketAddress addr,
            String method, String path, String key) throws IOException {
        return send(tls,addr,"GET",AUTH_PATH,Map.of("Host",AUTH,"X-Forwarded-Host",PUBLIC,"X-Forwarded-Proto","https",
            "X-Forwarded-Method",method,"X-Forwarded-Uri",path,"Authorization","Bearer "+key),null);
    }

    private static String proof(SSLContext tls, InetSocketAddress addr, String method, String path, String key) throws IOException {
        try (var reply = authorize(tls,addr,method,path,key)) {
            assertEquals(200,reply.status());
            var proof = reply.headers().get(PROOF.toLowerCase(Locale.ROOT));
            assertNotNull(proof);
            return proof;
        }
    }

    private static Map<String,String> headers(String key,String proof) {
        return Map.of("Host",TARGET,"Authorization","Bearer "+key,PROOF,proof);
    }

    private static InetSocketAddress address(int port) { return new InetSocketAddress("127.0.0.1",port); }

    private static LegacyMcpOwnerProcess.Listener listener(Path folder,int port,String authority,String path,
            String pass,String pin) throws Exception {
        return new LegacyMcpOwnerProcess.Listener("127.0.0.1",port,authority,path,folder.resolve("localhost.p12").toString(),pass,
            trust(folder.resolve("fixture-gateway.p12"),folder.resolve("client-trust.p12")),pass,Set.of(pin));
    }

    private static String trust(Path from, Path to) throws Exception {
        var source = KeyStore.getInstance("PKCS12");
        try (var in = Files.newInputStream(from)) { source.load(in,P12); }
        var trust = KeyStore.getInstance("PKCS12");
        trust.load(null,null);
        trust.setCertificateEntry("anchor",source.getCertificate("fixture"));
        try (var out = Files.newOutputStream(to)) { trust.store(out,P12); }
        return to.toString();
    }

    private static String secret(Path work,String name,String value) throws IOException {
        return Files.writeString(work.resolve(name), value+"\n").toString();
    }

    private static void mark(Path work,String name) throws IOException { Files.createFile(work.resolve(name)); }
    private static String log(Path work,String name) throws IOException {
        var path = work.resolve(name+".log");
        return Files.isRegularFile(path) && Files.size(path)<=64*1024 ? Files.readString(path) : "";
    }
    @FunctionalInterface interface Check { boolean done() throws Exception; }
    private static void await(Check condition,int seconds,String failure) throws Exception {
        long until = System.nanoTime()+Duration.ofSeconds(seconds).toNanos();
        while (System.nanoTime()-until<0) {
            if (condition.done()) return;
            Thread.sleep(30);
        }
        fail(failure);
    }

    private LegacyMcpPackagedOwnerFixture() { }
}
