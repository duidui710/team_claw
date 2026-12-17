package com.ciic.platform;

import java.net.URI;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LegacyMcpReleaseProbeExchangeTest {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final String AUTHORITY="market.invalid";
    private static final String TARGET="fixture-target.fixture.svc.cluster.local";
    private static final URI ORIGIN=URI.create("https://business.invalid:8445");
    private static final String AUTH="Bearer mp-"+"a".repeat(43);
    private final String job=KeyVault.id("release");
    private final String path="/mcp-servers/"+LegacyMcpRevision.previewName(job);
    private final LegacyMcpProtectedReleaseBinding.Owner owner=new LegacyMcpProtectedReleaseBinding.Owner(
        UUID.randomUUID().toString(),"c".repeat(64),new LegacyMcpProtectedReleaseBinding.Mount(
        KeyVault.id("cap"),KeyVault.id("revision"),KeyVault.id("interface"),"/mcp-servers/verified",AUTHORITY,
        "/upstream","/upstream/sse",ORIGIN),new LegacyMcpProtectedReleaseBinding.Peer("fixture-signer","fixture",UUID.randomUUID().toString(),8443),
        new LegacyMcpProtectedReleaseBinding.Peer("fixture-target","fixture",UUID.randomUUID().toString(),8444),"/sign","/protected");
    private final LegacyMcpReleaseProbePermit permits=mock(LegacyMcpReleaseProbePermit.class);
    private final AtomicLong clock=new AtomicLong();
    private final LegacyMcpReleaseProbeExchange exchange=new LegacyMcpReleaseProbeExchange(owner,permits,clock::get);
    private final LegacyMcpReleaseProbePermit.Decision decision=new LegacyMcpReleaseProbePermit.Decision(job,"a".repeat(64),
        new LegacyMcpRoute(path,"/upstream","/sse"));
    private final String targetPrefix=LegacyMcpReleaseProbeExchange.targetPrefix(owner,job);
    private final byte[] message=JSON.writeValueAsBytes(LegacyMcpProbeMessages.list(UUID.randomUUID().toString()));

    @Test void proofBindsThePrivateAuthorityRewrittenPathAndCurrentPermitAndIsSpentOnce(){
        enable();
        assertTrue(exchange.issue(AUTHORITY,"https","GET",owner.mount().publicPath()+"/sse",AUTH).isEmpty());
        assertTrue(exchange.issue(AUTHORITY,"http","GET",path+"/sse",AUTH).isEmpty());
        assertTrue(exchange.issue(AUTHORITY,"https","GET",path+"/sse?extra=1",AUTH).isEmpty());
        assertTrue(exchange.issue(AUTHORITY,"https","GET",path+"/sse","Bearer sk-"+"a".repeat(43)).isEmpty());
        var token=issueGet();
        assertTrue(exchange.consumeGet("wrong.invalid",targetPrefix+"/sse",AUTH,token).isEmpty());
        assertTrue(exchange.consumeGet(TARGET,owner.targetPrefix()+"/sse",AUTH,token).isEmpty());
        assertTrue(exchange.consumeGet(TARGET,targetPrefix+"/sse",AUTH,token).isEmpty());
        token=issueGet();
        assertEquals(ORIGIN.resolve("/upstream/sse"),exchange.consumeGet(TARGET,targetPrefix+"/sse",AUTH,token).orElseThrow().target());
        assertTrue(exchange.consumeGet(TARGET,targetPrefix+"/sse",AUTH,token).isEmpty());
    }

    @Test void onlyTheExactActiveProbePostCanUseItsOneTimeProof(){
        enable();
        var opened=exchange.consumeGet(TARGET,targetPrefix+"/sse",AUTH,issueGet()).orElseThrow();
        var event="/upstream/messages?session_id=fixture-only";
        String alias;
        try(var connection=exchange.register(opened,event)){
            alias=connection.publicMessagePath();
            var privateTarget=targetPrefix+alias.substring(path.length());
            var token=issuePost(alias);
            assertTrue(exchange.consumeGet(TARGET,privateTarget,AUTH,token).isEmpty());
            assertTrue(exchange.consumePost(TARGET,privateTarget,AUTH,token,message).isEmpty());
            assertTrue(exchange.consumePost(TARGET,privateTarget,AUTH,issuePost(alias),
                JSON.writeValueAsBytes(java.util.Map.of("jsonrpc","2.0","id",UUID.randomUUID().toString(),"method","tools/call"))).isEmpty());
            var post=exchange.consumePost(TARGET,privateTarget,AUTH,issuePost(alias),message).orElseThrow();
            assertEquals(ORIGIN.resolve(event),post.target());
            assertEquals(JSON.readTree(message),JSON.readTree(post.body()));
            token=issuePost(alias);
            connection.close();
            assertTrue(exchange.consumePost(TARGET,privateTarget,AUTH,token,message).isEmpty());
        }
        assertTrue(exchange.issue(AUTHORITY,"https","POST",alias,AUTH).isEmpty());
    }

    @Test void revokedExpiredOrUnavailableStateCannotUseAnEarlierProofOrKeepARelayAuthorized(){
        enable();
        var opened=exchange.consumeGet(TARGET,targetPrefix+"/sse",AUTH,issueGet()).orElseThrow();
        assertTrue(exchange.stillOpen(opened,AUTH));
        var expired=issueGet();
        clock.addAndGet(Duration.ofSeconds(5).toNanos());
        assertTrue(exchange.consumeGet(TARGET,targetPrefix+"/sse",AUTH,expired).isEmpty());
        var revoked=issueGet();
        when(permits.authorize(owner,AUTHORITY,path,AUTH)).thenReturn(Optional.empty());
        assertFalse(exchange.stillOpen(opened,AUTH));
        assertTrue(exchange.consumeGet(TARGET,targetPrefix+"/sse",AUTH,revoked).isEmpty());
        enable();
        var unavailable=issueGet();
        when(permits.authorize(owner,AUTHORITY,path,AUTH)).thenThrow(new LegacyMcpCommittedAccess.Unavailable());
        assertThrows(LegacyMcpCommittedAccess.Unavailable.class,()->exchange.consumeGet(TARGET,targetPrefix+"/sse",AUTH,unavailable));
        enable();
        assertTrue(exchange.consumeGet(TARGET,targetPrefix+"/sse",AUTH,unavailable).isEmpty());
    }

    private void enable(){doReturn(Optional.of(decision)).when(permits).authorize(owner,AUTHORITY,path,AUTH);}
    private String issueGet(){return exchange.issue(AUTHORITY,"https","GET",path+"/sse",AUTH).orElseThrow();}
    private String issuePost(String alias){return exchange.issue(AUTHORITY,"https","POST",alias,AUTH).orElseThrow();}
}
