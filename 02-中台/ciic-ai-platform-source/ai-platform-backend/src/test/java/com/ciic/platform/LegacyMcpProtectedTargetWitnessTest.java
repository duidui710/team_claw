package com.ciic.platform;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static com.ciic.platform.LegacyMcpObserverTransport.JSON;
import static org.junit.jupiter.api.Assertions.*;

/** The verifier supplies only loopback HTTPS transport to the independent, read-only fixture Pod. */
@EnabledIfEnvironmentVariable(named="LEGACY_MCP_TARGET_WITNESS_FIXTURE",matches=".+")
class LegacyMcpProtectedTargetWitnessTest {
    @Test void rejectsStaleOwnerOnlyAfterReadingTheRealReplacementAndAcceptsItsCurrentEpoch() throws Exception {
        var fixture=JSON.readTree(Files.readAllBytes(Path.of(System.getenv("LEGACY_MCP_TARGET_WITNESS_FIXTURE"))));
        var current=fixture.required("current");
        var owner=JSON.treeToValue(current.required("owner"),LegacyMcpProtectedReleaseBinding.Owner.class);
        var mount=owner.mount();
        var scope=new LegacyMcpProtectedReleaseBinding.Scope(fixture.required("jobId").asText(),mount.capabilityId(),
            mount.revisionId(),null,mount.interfaceId());
        var route=LegacyMcpRoute.read(mount.publicPath(),mount.upstreamPrefix(),mount.upstreamSsePath()).orElseThrow();
        var approved=new LegacyMcpPublication.BoundPlan(
            new LegacyMcpPublication.Plan(route,new LegacyMcpPublication.NativeSuffix("stock-config","/sse")),
            new LegacyMcpPublication.Source("fixture-upstream","fixture-business","fixture-business.dns",
                new NativeRegistryLink("a".repeat(64),"fixture-bridge",NativeRegistryLink.SCOPE,"b".repeat(64))));
        var binding=new LegacyMcpProtectedReleaseBinding(scope,approved,mount.businessOrigin(),owner);
        var transport=new LegacyMcpObserverTransport(true,"https://unreachable-api.invalid","https://unreachable-gateway.invalid",
            fixture.required("origin").asText(),fixture.required("ca").asText(),fixture.required("tokenFile").asText(),
            LegacyMcpProtectedDeliveryObserver.PATH);
        var observer=new LegacyMcpProtectedDeliveryObserver(fixture.required("cluster").asText(),
            fixture.required("namespace").asText(),transport,Clock.systemUTC());
        var previousEpoch=fixture.required("previousEpoch").asText();
        var currentEpoch=current.required("epoch").asText();
        assertNotEquals(previousEpoch,currentEpoch);
        var fence=new AtomicInteger();
        var failure=assertThrows(ApiException.class,()->observer.requireIndependent(binding,previousEpoch,fence::incrementAndGet));
        assertEquals(503,failure.status);
        assertEquals("LEGACY_MCP_PROTECTED_DELIVERY_UNAVAILABLE",failure.code);
        assertEquals(2,fence.get(),"must have parsed a valid live HTTPS response; a transport failure is not stale-generation evidence");
        observer.requireIndependent(binding,currentEpoch,fence::incrementAndGet);
        assertEquals(4,fence.get());
    }
}
