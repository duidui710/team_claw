package com.ciic.platform;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

/** Transport only: real private mTLS listeners and real Market witness, with frozen fixture receipts. */
@EnabledOnOs(OS.LINUX)
class RestMcpDeploymentWitnessMultiGenerationTest {
    private static final String TARGET = "rest-receiver.fixture.invalid";
    private static final String FIRST = "127.0.0.2", SECOND = "127.0.0.3";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @TempDir Path work;

    @Test void twoJobsOfSameRevisionUseDistinctPinnedReceiversAtOneAuthority() throws Exception {
        var observer = keys(work,"observer.fixture.invalid");
        var oldKeys = material("old");
        var newKeys = material("new");
        assertNotEquals(pin(oldKeys.target()),pin(newKeys.target()));
        var oldClaim = claim('1');
        var newClaim = claim('2');
        assertEquals(oldClaim.request().enrollment().release(),newClaim.request().enrollment().release());
        int targetPort = port(FIRST);
        String authority = TARGET+":"+targetPort;
        try (var oldOwner = start(oldClaim,oldKeys,observer,FIRST,targetPort,"3".repeat(64));
             var newOwner = start(newClaim,newKeys,observer,SECOND,targetPort,"4".repeat(64))) {
            assertEquals(targetPort,oldOwner.http().targetAddress().getPort());
            assertEquals(targetPort,newOwner.http().targetAddress().getPort());
            var witness = observer(oldKeys,newKeys);
            register(oldClaim,oldOwner.issuer(),oldOwner.target());
            register(newClaim,newOwner.issuer(),newOwner.target());
            var endpoint = new RestMcpAggregateProjection.ReceiverEndpoint(authority,"fixture-receiver",9443,"fixture/tls");
            var first = witness.verify(List.of(oldClaim,newClaim),endpoint);
            assertEquals(List.of(oldClaim.request().jobId(),newClaim.request().jobId()),
                first.stream().map(RestMcpOwnerAttestation.Verified::jobId).toList());
            assertEquals(List.of("3".repeat(64),"4".repeat(64)),
                first.stream().map(RestMcpOwnerAttestation.Verified::generation).toList());

            // A stale address cannot substitute a different leaf, even though both authorize the same DNS name.
            register(newClaim,newOwner.issuer(),new RestMcpDeploymentWitness.Listener(authority,FIRST,pin(newKeys.target())));
            assertThrows(IOException.class,() -> witness.verify(List.of(newClaim),endpoint));
            // Even the real old leaf plus its real address cannot supply receipts for the new frozen job.
            register(newClaim,newOwner.issuer(),oldOwner.target());
            assertThrows(IOException.class,() -> witness.verify(List.of(newClaim),endpoint));
            register(newClaim,newOwner.issuer(),newOwner.target());
            assertEquals(first.reversed(),witness.verify(List.of(newClaim,oldClaim),endpoint));
        }
    }

    private record Keys(String issuerDns, KeyStore issuer, KeyStore target) { }
    private record Owner(RestMcpPrivateHttp http, RestMcpDeploymentWitness.Listener issuer,
                         RestMcpDeploymentWitness.Listener target) implements AutoCloseable {
        @Override public void close() { http.close(); }
    }

    private Keys material(String label) throws Exception {
        var dir = Files.createDirectory(work.resolve(label));
        String issuer = label+"-issuer.fixture.invalid";
        return new Keys(issuer,keys(dir,issuer),keys(dir,TARGET));
    }

    private Owner start(RestMcpDeploymentStore.Claimed claim, Keys keys, KeyStore observer, String address,
                        int targetPort, String generation) throws Exception {
        int issuerPort = port(address);
        String issuerAuthority = keys.issuerDns()+":"+issuerPort;
        String authority = TARGET+":"+targetPort;
        String issuerPin = pin(keys.issuer()), targetPin = pin(keys.target());
        var request = claim.request();
        var release = request.enrollment().release();
        var mount = new RestMcpCommittedAccess.Mount(release.capabilityId(),release.revisionId(),release.interfaceId(),
            request.publicPath(),release.entryIngress());
        var guard = new RestMcpGuardedCall(new RestMcpCommittedAccess(null,null),mount,
            decision -> { throw new AssertionError("Attestation must not enter the business path"); },gatewayPin());
        var registration = new RestMcpPrivateHttp.Registration("public.fixture.invalid",mount.path(),
            "rest-"+"a".repeat(24)+"___find",guard);
        var readiness = new RestMcpPrivateHttp.Readiness(pin(observer),authority,(issuer,nonce) ->
            JSON.writeValueAsBytes(new RestMcpOwnerProcess.Receipt(issuer?"issuer":"target",nonce,request.jobId(),
                release.interfaceId(),release.configurationDigest(),claim.manifestDigest(),generation,generation,
                issuerPin,targetPin,Set.of(gatewayPin()),"/issue")));
        var http = new RestMcpPrivateHttp(listener(address,issuerPort,keys.issuer(),observer),
            listener(address,targetPort,keys.target(),observer),issuerAuthority,"/issue",Map.of(gatewayPin(),registration),
            (binding,uri,body) -> { throw new AssertionError("Attestation must not call an upstream"); },null,readiness);
        return new Owner(http,new RestMcpDeploymentWitness.Listener(issuerAuthority,address,issuerPin),
            new RestMcpDeploymentWitness.Listener(authority,address,targetPin));
    }

    private RestMcpDeploymentWitness observer(Keys first, Keys second) throws Exception {
        String password = "fixture-pass";
        var passwordFile = Files.writeString(work.resolve("pass"),password+"\n");
        var identity = work.resolve("observer.fixture.invalid.p12");
        var trustStore = KeyStore.getInstance("PKCS12");
        trustStore.load(null,null);
        int n = 0;
        for (var store : List.of(first.issuer(),first.target(),second.issuer(),second.target()))
            trustStore.setCertificateEntry("fixture-"+n++,store.getCertificate("fixture"));
        var trust = work.resolve("observer-trust.p12");
        try (var out = Files.newOutputStream(trust)) { trustStore.store(out,password.toCharArray()); }
        var profile = new RestMcpDeploymentWitness.Profile(work.toString(),
            new RestMcpOwnerProcess.Store(identity.toString(),passwordFile.toString()),
            new RestMcpOwnerProcess.Store(trust.toString(),passwordFile.toString()));
        var serialized = JSON.writeValueAsBytes(profile);
        var file = Files.write(work.resolve("profile.json"),serialized);
        return new RestMcpDeploymentWitness(file.toString(),CallContents.sha(serialized));
    }

    private void register(RestMcpDeploymentStore.Claimed claim, RestMcpDeploymentWitness.Listener issuer,
                          RestMcpDeploymentWitness.Listener target) throws IOException {
        var request = claim.request();
        Files.write(work.resolve(request.jobId()+"."+request.enrollment().release().interfaceId()+".json"),
            JSON.writeValueAsBytes(new RestMcpDeploymentWitness.Registration(issuer,target,Set.of(gatewayPin()))));
    }

    private static RestMcpDeploymentStore.Claimed claim(char job) {
        var release = new RestMcpDeploymentBindings.Release("cap-"+"a".repeat(32),"revision-"+"b".repeat(32),
            "interface-"+"c".repeat(32),"b".repeat(64),"fixture-stable");
        var request = new RestMcpAggregateStage.DeploymentRequest("release-"+String.valueOf(job).repeat(32),
            "/mcp/fixture","fixture-stable",new RestMcpDeploymentBindings.Enrollment(release,List.of()));
        return new RestMcpDeploymentStore.Claimed(request,CallContents.sha(request.jobId().getBytes(StandardCharsets.UTF_8)));
    }

    private static int port(String address) throws IOException {
        try (var socket = new ServerSocket()) {
            socket.bind(new InetSocketAddress(address,0));
            return socket.getLocalPort();
        }
    }
    private static KeyStore keys(Path dir,String dns) throws Exception {
        LegacyMcpPrivateHttpTest.keyStore(dir,dns);
        return LegacyMcpPrivateHttpTest.readKeyStore(dir.resolve(dns+".p12"));
    }
    private static String pin(KeyStore keys) throws Exception { return LegacyMcpPrivateHttpTest.digest(keys); }
    private static String gatewayPin() { return "f".repeat(64); }
    private static RestMcpPrivateHttp.Listener listener(String address,int port,KeyStore identity,KeyStore observer) throws Exception {
        return new RestMcpPrivateHttp.Listener(new InetSocketAddress(address,port),LegacyMcpPrivateHttpTest.tls(identity,observer));
    }
}
