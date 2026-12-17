package com.ciic.platform;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static com.ciic.platform.LegacyMcpObserverTransport.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** Only run by the isolated Pod verifier; no real Kubernetes credential is passed to Java. */
@EnabledIfEnvironmentVariable(named="LEGACY_MCP_OWNER_WITNESS_FIXTURE", matches=".+")
class LegacyMcpReleaseOwnerWitnessTest {
    @Test void observesLiveRegisteredOwnerAndDeniesInvalidCredentialsOrScope() throws Exception {
        var fixture=JSON.readTree(Files.readAllBytes(Path.of(System.getenv("LEGACY_MCP_OWNER_WITNESS_FIXTURE"))));
        String ca=fixture.required("ca").asText(), origin=fixture.required("origin").asText();
        var connection=new NativeGatewayConnection(new NativeGatewayConnection.Settings(
            NativeGatewayConnection.Mode.KUBERNETES,fixture.required("cluster").asText(),
            "https://unreachable-api.invalid", "https://unreachable-gateway.invalid",fixture.required("namespace").asText(),
            "higress","market-fixture","key-auth.internal","capture","default",
            fixture.required("dummyNativeTokenFile").asText(),ca,""));
        var expected=fixture.required("expected");
        var mount=JSON.treeToValue(expected.required("owner").required("mount"),LegacyMcpProtectedReleaseBinding.Mount.class);
        var scope=new LegacyMcpProtectedReleaseBinding.Scope("release-"+"a".repeat(32),mount.capabilityId(),
            mount.revisionId(),null,mount.interfaceId());
        var route=LegacyMcpRoute.read(mount.publicPath(),mount.upstreamPrefix(),mount.upstreamSsePath()).orElseThrow();
        var observer=new LegacyMcpReleaseOwnerObserver(connection,origin,ca,fixture.required("tokenFile").asText());
        var leases=new AtomicInteger();
        var actual=observer.observe(scope,route,leases::incrementAndGet);
        assertTrue(actual.epoch().equals(expected.required("epoch").asText()),"runtime generation differs from direct cluster read");
        assertTrue(actual.owner().equals(JSON.treeToValue(expected.required("owner"),LegacyMcpProtectedReleaseBinding.Owner.class)),
            "sealed owner differs from direct cluster read");
        actual.requireUnchanged(observer.observe(scope,route,leases::incrementAndGet));
        assertEquals(4,leases.get());

        String otherRevision="revision-"+(scope.revisionId().endsWith("9")?"8":"9").repeat(32);
        var unknown=new LegacyMcpProtectedReleaseBinding.Scope(scope.jobId(),scope.capabilityId(),otherRevision,null,scope.interfaceId());
        assertUnavailable(()->observer.observe(unknown,route,leases::incrementAndGet));
        var wrongToken=new LegacyMcpReleaseOwnerObserver(connection,origin,ca,fixture.required("wrongTokenFile").asText());
        assertUnavailable(()->wrongToken.observe(scope,route,leases::incrementAndGet));
        assertEquals(6,leases.get(),"failed reads must not report a completed observation");
    }

    private static void assertUnavailable(org.junit.jupiter.api.function.Executable action){
        assertEquals("LEGACY_MCP_RELEASE_OWNER_UNAVAILABLE",assertThrows(ApiException.class,action).code);
    }
}
