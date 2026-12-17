package com.ciic.platform;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class LegacyMcpPrivateRequestsTest {
    private static final String AUTHORITY = "auth.internal:8443", PROOF = LegacyMcpGuardedExchange.PROOF_HEADER;
    private static final String PUBLIC = "market.example", TARGET = "target.internal:8444";
    private static final String AUTH_PATH = "/_authorize", TARGET_PREFIX = "/protected";
    private static final String KEY = "sk-"+"a".repeat(43);
    private static final String BEARER = "Bearer "+KEY;
    private final URI business = URI.create("https://business.internal");
    private final LegacyMcpCommittedAccess.Mount mount = new LegacyMcpCommittedAccess.Mount(
        KeyVault.id("cap"),KeyVault.id("revision"),KeyVault.id("interface"),"/mcp-servers/fixture");
    private final LegacyMcpRoute route = new LegacyMcpRoute(mount.path(),"/service","/sse");
    private final LegacyMcpCommittedAccess.Decision decision = new LegacyMcpCommittedAccess.Decision(KeyVault.id("app"),route);
    private final LegacyMcpSessions sessions = new LegacyMcpSessions(()->0,Duration.ofMinutes(1),4);
    private final AtomicInteger reads = new AtomicInteger();
    private final LegacyMcpPrivateRequests listener = new LegacyMcpPrivateRequests(new LegacyMcpGuardedExchange((m,key)->{
        reads.incrementAndGet();
        return mount.equals(m) && KEY.equals(key) ? Optional.of(decision) : Optional.empty();
    },sessions,new LegacyMcpGuardedExchange.Deployment(mount,route,PUBLIC,TARGET,TARGET_PREFIX,business),
        ()->0,Duration.ofSeconds(8),16),AUTHORITY,AUTH_PATH);

    @Test void authorizerUsesAuthenticatedTransportAndOnlyItsExactEndpoint() {
        var headers = forwards("GET",route.publicSsePath());
        assertTrue(listener.issue(new LegacyMcpPrivateRequests.Request(false,"GET",AUTH_PATH,headers)).isEmpty());
        assertTrue(listener.issue(new LegacyMcpPrivateRequests.Request(true,"POST",AUTH_PATH,headers)).isEmpty());
        assertTrue(listener.issue(new LegacyMcpPrivateRequests.Request(true,"GET",AUTH_PATH+"?unexpected=1",headers)).isEmpty());
        assertTrue(issue(replace(headers,"Host",List.of(PUBLIC))).isEmpty());
        assertTrue(issue(replace(headers,"x-forwarded-host",List.of(PUBLIC,PUBLIC))).isEmpty());
        assertTrue(issue(replace(headers,"X-FORWARDED-HOST",List.of(PUBLIC))).isEmpty());
        assertTrue(issue(replace(headers,"x-forwarded-uri",List.of(route.publicSsePath()+",other"))).isEmpty());
        assertTrue(issue(replace(headers,"Content-Length",List.of("3"))).isEmpty());
        assertTrue(issue(replace(headers,"Transfer-Encoding",List.of("chunked"))).isEmpty());
        assertEquals(0,reads.get());
        assertTrue(issue(headers).isPresent());
        assertEquals(1,reads.get());
    }

    @Test void targetDoesNotUseForwardedIdentityAuthorityOrUri() {
        String ticket = issue(forwards("GET",route.publicSsePath())).orElseThrow();
        String rewrite = TARGET_PREFIX+route.sseSuffix();
        var headers = replace(target(ticket),"X-Forwarded-Host",List.of(PUBLIC));
        headers = replace(headers,"X-Forwarded-Uri",List.of(rewrite));
        var req = new LegacyMcpPrivateRequests.Request(false,"GET",rewrite,headers);
        assertTrue(listener.admit(req,0).isEmpty());
        assertTrue(admit("GET",rewrite,replace(headers,"Host",List.of(PUBLIC)),0).isEmpty());
        assertTrue(admit("GET",rewrite,replace(headers,"Authorization",List.of(BEARER,BEARER)),0).isEmpty());
        assertTrue(admit("GET",rewrite,replace(headers,PROOF,List.of(ticket+","+ticket)),0).isEmpty());
        assertEquals(1,reads.get());
        // The syntactically valid proof with a different actual raw URI is spent, but cannot reach business.
        assertTrue(admit("GET",rewrite+"?unexpected=1",headers,0).isEmpty());
        assertTrue(admit("GET",rewrite,headers,0).isEmpty());
        var good = issue(forwards("GET",route.publicSsePath())).orElseThrow();
        assertEquals(business.resolve("/service/sse"),admit("GET",rewrite,replace(headers,PROOF,List.of(good)),0)
            .orElseThrow().businessTarget());
    }

    @Test void messageMutationOnlyConsumesAfterStrictBoundedBodyIntake() {
        try (var opened = sessions.register(mount,decision,business,"/service/messages?session_id=private")) {
            String publicMessage = opened.publicMessagePath();
            String actualMessage = TARGET_PREFIX + publicMessage.substring(mount.path().length());
            var ticket = issue(forwards("POST",publicMessage)).orElseThrow();
            var headers = replace(target(ticket),"Content-Type",List.of("application/json"));
            headers = replace(headers,"Content-Length",List.of("2"));
            assertTrue(admit("POST",actualMessage,headers,0).isEmpty());
            assertTrue(admit("POST",actualMessage,headers,3).isEmpty());
            assertTrue(admit("POST",actualMessage,headers,LegacyMcpBusinessTransport.MAX_JSON_BYTES+1).isEmpty());
            assertTrue(admit("POST",actualMessage,replace(headers,"Transfer-Encoding",List.of("chunked")),2).isEmpty());
            assertTrue(admit("POST",actualMessage,replace(headers,"Content-Type",List.of("text/plain")),2).isEmpty());
            assertTrue(admit("POST",actualMessage,replace(headers,"Content-Encoding",List.of("gzip")),2).isEmpty());
            assertEquals(1,reads.get());
            assertTrue(admit("POST",actualMessage,headers,2).isPresent());
            assertTrue(admit("POST",actualMessage,headers,2).isEmpty());
            assertEquals(2,reads.get());
        }
    }

    private Optional<String> issue(Map<String,List<String>> headers) {
        return listener.issue(new LegacyMcpPrivateRequests.Request(true,"GET",AUTH_PATH,headers));
    }
    private Optional<LegacyMcpGuardedExchange.Admission> admit(String method,String rawUri, Map<String,List<String>> headers,int body) {
        return listener.admit(new LegacyMcpPrivateRequests.Request(true,method,rawUri,headers),body);
    }
    private static Map<String,List<String>> target(String proof) {
        return Map.of("Host",List.of(TARGET),"Authorization",List.of(BEARER),PROOF,List.of(proof));
    }
    private static Map<String,List<String>> forwards(String method,String uri) {
        return Map.of("Host",List.of(AUTHORITY),"Authorization",List.of(BEARER),"x-forwarded-host",List.of(PUBLIC),
            "x-forwarded-uri",List.of(uri),"x-forwarded-method",List.of(method),"x-forwarded-proto",List.of("https"));
    }
    private static Map<String,List<String>> replace(Map<String,List<String>> values,String key,List<String> value) {
        var result = new LinkedHashMap<>(values);
        result.put(key,value);
        return result;
    }
}
