package com.ciic.platform;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class OperationCaptureArtifactTest {
    @TempDir Path folder;

    @Test void rejectsObserverWithoutScopeMarkerBeforeOperationCapture() throws Exception {
        var spec = pinned(WasmVerifierFixture.providedOr("platform-call-recorder-late-upstream.wasm", null));
        assertRejected(spec);
    }

    @Test void requiresNativeScopeMarkerAndAgreesWithTheExplicitResourceDigest() throws Exception {
        var spec = pinned(WasmVerifierFixture.reactor("native-route-scope-v1"));
        assertDoesNotThrow(() -> OperationCaptureNative.verifyArtifact(spec, false));
        assertRejected(Map.of("url", spec.get("url"), "sha256", "a".repeat(64)));
        assertRejected(Map.of());
    }

    @Test void requiresTheAdditionalMarkerOnlyForCachedOperations() throws Exception {
        var oldScoped = pinned(WasmVerifierFixture.providedOr(
            "native-boundary-candidates/group-scoped-recorder-interface-guards-20261210.wasm", "native-route-scope-v1"));
        assertDoesNotThrow(() -> OperationCaptureNative.verifyArtifact(oldScoped, false));
        assertEquals("OPERATION_CAPTURE_ARTIFACT_INVALID", assertThrows(ApiException.class,
            () -> OperationCaptureNative.verifyArtifact(oldScoped, true)).code);
        var current = pinned(WasmVerifierFixture.reactor("native-route-scope-v1,native-route-cache-v1"));
        assertDoesNotThrow(() -> OperationCaptureNative.verifyArtifact(current, true));
    }

    @Test void generatesExactCacheAttributionOnlyForTheCachedOperation() {
        var adapter = new CapabilityNativeAdapter(null, new NativeCaptureConfiguration(false, ""), true,
            "http://127.0.0.1:18874", "http://127.0.0.1:18322");
        var snapshot = CapabilityModels.decode("""
            {"interfaces":[
              {"interfaceId":"iface-a","key":"get","path":"/shared","protocol":"HTTP",
               "operation":{"method":"GET"},"responseCache":{"ttlSeconds":60}},
              {"interfaceId":"iface-b","key":"post","path":"/shared","protocol":"HTTP",
               "operation":{"method":"POST"}}
            ]}
            """);
        var nativeCapture = new OperationCaptureNative(adapter);
        var job = Map.<String,Object>of("capability_id", "cap-a", "revision_id", "rev-a");
        var credential = List.of(Map.of("name", "PLATFORM_CAPTURE_KEY", "valueFrom", "HOST"));
        for (var operation : snapshot.interfaces()) {
            var route = "platform-route-" + operation.interfaceId();
            var config = nativeCapture.resource(job, operation, "platform-operation-record-test", List.of(route),
                Map.of("vmConfig", Map.of("env", credential)), Map.of(), Map.of());
            var spec = adapter.map(config.get("spec"));
            assertEquals(Map.of("env", credential), spec.get("vmConfig"));
            var rules = (List<?>)spec.get("matchRules");
            assertEquals(1, rules.size());
            var rule = adapter.map(rules.getFirst());
            assertEquals(List.of(route), rule.get("ingress"));
            var scoped = adapter.map(rule.get("config"));
            assertEquals(Map.of(route, Map.of("interface_id", operation.interfaceId(), "capability_id", "cap-a",
                "revision_id", "rev-a", "protocol", "HTTP")), scoped.get("native_routes"));
            assertFalse(scoped.containsKey("routes"));
            assertFalse(scoped.containsKey("response_cache_details"));
            if (operation.responseCache() == null) assertFalse(scoped.containsKey("response_cache_interface_details"));
            else assertEquals(Map.of("iface-a", new ResponseCacheNative(adapter).detail(operation)),
                scoped.get("response_cache_interface_details"));
        }
    }

    @Test void onlyTheMatchingScopedCaptureWriteCanAcceptRotation() {
        String name = "platform-operation-record-" + "a".repeat(32);
        String wasm = "/wasm/";
        var release = Map.<String,Object>of("kind", "RELEASE");
        assertTrue(OperationCaptureNative.rotationCandidate(release,wasm,wasm+name,null));
        assertTrue(OperationCaptureNative.rotationCandidate(release,wasm,wasm+name,"operation-capture:"+name));
        assertFalse(OperationCaptureNative.rotationCandidate(release,wasm,wasm+name,"operation-capture-remove:"+name));
        assertFalse(OperationCaptureNative.rotationCandidate(release,wasm,wasm+name,"operation-capture:"+name+"-other"));
        assertFalse(OperationCaptureNative.rotationCandidate(release,wasm,"/ingress/"+name,null));
        assertFalse(OperationCaptureNative.rotationCandidate(release,wasm,wasm+"platform-operation-record",null));
        for (String kind : List.of("GRANT","REVOKE","UNPUBLISH"))
            assertFalse(OperationCaptureNative.rotationCandidate(Map.of("kind",kind),wasm,wasm+name,null));
    }

    @Test void onlyAnExactScopedReleaseRemovalCanRetireARotatedRecorder() {
        String name = "platform-operation-record-"+"a".repeat(32), wasm = "/wasm/";
        var release = Map.<String,Object>of("kind","RELEASE");
        String key = "operation-capture-remove:"+name;
        assertTrue(OperationCaptureNative.rotationRetirementCandidate(release,wasm,wasm+name,key));
        assertFalse(OperationCaptureNative.rotationRetirementCandidate(release,wasm,wasm+name,null));
        assertFalse(OperationCaptureNative.rotationRetirementCandidate(release,wasm,wasm+name,"operation-capture:"+name));
        assertFalse(OperationCaptureNative.rotationRetirementCandidate(release,wasm,wasm+name,key+"-other"));
        assertFalse(OperationCaptureNative.rotationRetirementCandidate(release,wasm,"/ingress/"+name,key));
        assertFalse(OperationCaptureNative.rotationRetirementCandidate(Map.of("kind","UNPUBLISH"),wasm,wasm+name,key));
    }

    @Test void rejectsNonBinaryDriftAndUnverifiedArtifactIdentity() throws Exception {
        var adapter = new CapabilityNativeAdapter(null, new NativeCaptureConfiguration(false,""),false,"", "");
        var old = pinned(WasmVerifierFixture.reactor("native-route-scope-v1"));
        var current = pinned(WasmVerifierFixture.reactor("native-route-scope-v1,native-route-cache-v1"));
        OperationCaptureNative.verifyArtifact(current,true);
        var before = Map.<String,Object>of("metadata", Map.of("labels",Map.of("owner","cap-a"),
            "annotations",Map.of("example.com/note","unchanged")),"spec",Map.of("url",old.get("url"),
            "sha256",old.get("sha256"),"priority",850,"vmConfig",Map.of("env",List.of()),
            "matchRules",List.of(Map.of("ingress",List.of("route-a")))));
        var live = adapter.copy(before);
        adapter.map(live.get("spec")).putAll(current);
        assertTrue(OperationCaptureNative.binaryRotationMatches(adapter,before,live,current));
        assertFalse(OperationCaptureNative.binaryRotationMatches(adapter,before,live,old));
        for (var field : Map.of("matchRules",List.of(),"priority",851,"vmConfig",Map.of(),
                "url",old.get("url"),"sha256",old.get("sha256")).entrySet()) {
            var edited = adapter.copy(live);
            adapter.map(edited.get("spec")).put(field.getKey(),field.getValue());
            assertFalse(OperationCaptureNative.binaryRotationMatches(adapter,before,edited,current),field.getKey());
        }
        for (String field : List.of("labels","annotations")) {
            var edited = adapter.copy(live);
            adapter.map(edited.get("metadata")).put(field,Map.of());
            assertFalse(OperationCaptureNative.binaryRotationMatches(adapter,before,edited,current),field);
        }
    }

    @Test void clusterOnlyVerificationUsesLocalBytesOnlyForTheExactPinnedUrl() throws Exception {
        var asset = pinned(WasmVerifierFixture.reactor("native-route-scope-v1"));
        String url = "http://capture.higress.svc.cluster.local/" + asset.get("sha256") + ".wasm";
        String local = Path.of(java.net.URI.create(asset.get("url").toString())).toString();
        assertEquals(asset.get("url"), NativeRouteCapture.verificationUrl(url,url,local));
        var other = url.replace("capture.higress", "another.higress");
        assertEquals(other, NativeRouteCapture.verificationUrl(other,url,local));
        assertThrows(ApiException.class, () -> NativeRouteCapture.verificationUrl(url,url,local+".wrong"));
        assertDoesNotThrow(() -> new TrialPluginArtifact().verify(NativeRouteCapture.verificationUrl(url,url,local),"native-route-scope-v1"));
    }

    private Map<String,Object> pinned(byte[] bytes) throws Exception {
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        var file = folder.resolve(sha + ".wasm");
        Files.write(file, bytes);
        return Map.of("url", file.toUri().toString(), "sha256", sha);
    }

    private static void assertRejected(Map<String,Object> spec) {
        assertEquals("OPERATION_CAPTURE_ARTIFACT_INVALID", assertThrows(ApiException.class,
            () -> OperationCaptureNative.verifyArtifact(spec, false)).code);
    }

}
