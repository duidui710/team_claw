package com.ciic.platform;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class LegacyMcpProtectedPreviewProbeTest {
    private static final List<URI> PAIR=List.of(URI.create("https://a.fixture.invalid"), URI.create("https://b.fixture.invalid"));
    private static final String PREFIX="/mcp-servers/"+ LegacyMcpIngress.PREVIEW_NAME_PREFIX+"a".repeat(32);
    private static final LegacyMcpRoute PREVIEW=new LegacyMcpRoute(PREFIX,"/business","/sse");
    private static final String AUTH="Bearer mp-"+"b".repeat(43);
    private static final LegacyMcpReleaseProbePermit.Permit PERMIT=new LegacyMcpReleaseProbePermit.Permit(AUTH);
    private static final JsonMapper JSON=JsonMapper.builder().build();

    @Test void oppositeReplicaPostsCompleteOnBothOriginalStreamsBeforeWithdrawal() throws Exception {
        var f=new Fixture(Mode.GOOD);
        f.verify(Duration.ofSeconds(2));
        assertEquals(List.of(1,1,1,0,0,0),f.positivePosts);
        assertEquals(List.of(0,1),f.positiveGets);
        assertEquals(6,f.denials);
        assertEquals(0,f.closed.getCount());
    }

    @Test void refusesUntrustedEndpointAndWrongRpcCorrelationBeforeRevoking() {
        for(var mode:List.of(Mode.ALTERNATE_ORIGIN,Mode.SHARED_ENDPOINT,Mode.WRONG_ID)) {
            var f=new Fixture(mode);
            assertThrows(IOException.class,()->f.verify(Duration.ofSeconds(2)),mode.name());
            assertFalse(f.revoked,mode.name());
            assertEquals(0,f.closed.getCount(),mode.name());
        }
    }

    @Test void neitherEofNorForgedOrTrailingFramesNorMalformedCloseCountsAsWithdrawal() {
        for(var mode:List.of(Mode.BARE_EOF,Mode.CROSS_STREAM_MARKER,Mode.EXTRA_EVENT,Mode.PARTIAL_TAIL,Mode.ABORTED_CLOSE)) {
            var f=new Fixture(mode);
            assertThrows(IOException.class,()->f.verify(Duration.ofSeconds(2)),mode.name());
            assertTrue(f.revoked,mode.name());
            assertEquals(0,f.denials,mode.name());
            assertEquals(0,f.closed.getCount(),mode.name());
        }
    }

    @Test void noncommittedRevocationAnd404Or202AfterRevocationAreNotSuccess() {
        for(var mode:List.of(Mode.REVOKE_FAILED,Mode.MISSING_POST,Mode.POST_STILL_LIVE)) {
            var f=new Fixture(mode);
            assertThrows(IOException.class,()->f.verify(Duration.ofSeconds(2)),mode.name());
            assertEquals(0,f.closed.getCount(),mode.name());
        }
    }

    @Test void openStreamAfterMarkerIsTimedOutAndClosed() throws Exception {
        var f=new Fixture(Mode.NO_EOF);
        assertThrows(HttpTimeoutException.class,()->f.verify(Duration.ofMillis(800)));
        assertTrue(f.closed.await(3,TimeUnit.SECONDS));
    }

    @Test void neverRequestsAnAliasOfTheSameReplicaOrSendsAfterLeaseLoss() {
        var f=new Fixture(Mode.GOOD);
        var verifier=new LegacyMcpProtectedPreviewProbe(f::send,Duration.ofSeconds(2));
        assertThrows(IllegalArgumentException.class,()->verifier.verify(
            List.of(PAIR.getFirst(),URI.create("https://A.fixture.invalid:443")),PREVIEW,PERMIT,()->{},f::revoke));
        assertThrows(IOException.class,()->verifier.verify(PAIR,PREVIEW,PERMIT,()->{throw new IllegalStateException();},f::revoke));
        assertTrue(f.positiveGets.isEmpty());
    }

    enum Mode { GOOD, ALTERNATE_ORIGIN, SHARED_ENDPOINT, WRONG_ID, BARE_EOF, CROSS_STREAM_MARKER, EXTRA_EVENT,
        PARTIAL_TAIL, ABORTED_CLOSE, REVOKE_FAILED, MISSING_POST, POST_STILL_LIVE, NO_EOF }

    private static final class Fixture {
        private final Mode mode;
        private final String[] paths={path("c"),path("d")};
        private final PipedOutputStream[] output={new PipedOutputStream(),new PipedOutputStream()};
        private final CountDownLatch closed=new CountDownLatch(2);
        private final List<Integer> positivePosts=new ArrayList<>(),positiveGets=new ArrayList<>();
        private boolean revoked;
        private int denials;

        Fixture(Mode mode){this.mode=mode;}

        void verify(Duration time) throws Exception {
            new LegacyMcpProtectedPreviewProbe(this::send,time).verify(PAIR,PREVIEW,PERMIT,()->{},this::revoke);
        }

        LegacyMcpProtectedPreviewProbe.Reply send(URI replica,String path,String auth,Map<String,Object> document) throws IOException {
            int index=PAIR.indexOf(replica);
            assertTrue(index>=0);
            assertTrue(AUTH.equals(auth));
            if (revoked) {
                denials++;
                return empty(document!=null&&mode==Mode.MISSING_POST?404:document!=null&&mode==Mode.POST_STILL_LIVE?202:403);
            }
            if (document==null) {
                assertTrue(PREVIEW.publicSsePath().equals(path));
                positiveGets.add(index);
                var input=new PipedInputStream(output[index],8192) {
                    @Override public int read(byte[] b,int off,int len) throws IOException {
                        var result=super.read(b,off,len);
                        if(result<0&&mode==Mode.ABORTED_CLOSE) throw new IOException("Unclean fixture closure");
                        return result;
                    }
                    @Override public void close() throws IOException { try {super.close();} finally{closed.countDown();} }
                };
                String endpoint=mode==Mode.ALTERNATE_ORIGIN?"https://untrusted.fixture.invalid"+paths[index]:
                    mode==Mode.SHARED_ENDPOINT?paths[0]:paths[index];
                frame(index,"endpoint",endpoint);
                return new LegacyMcpProtectedPreviewProbe.Reply(200,List.of("text/event-stream"),input);
            }
            positivePosts.add(index);
            int original=1-index;
            assertTrue(paths[original].equals(path));
            assertTrue(LegacyMcpProbeMessages.canonicalize(JSON.writeValueAsBytes(document)).isPresent());
            String method=(String)document.get("method");
            var result=switch(method){
                case "initialize" -> Map.of("protocolVersion",LegacyMcpProbeMessages.VERSION,"capabilities",Map.of("tools",Map.of()),
                    "serverInfo",Map.of("name","synthetic"));
                case "tools/list" -> Map.of("tools",List.of(Map.of("name","synthetic")));
                case "notifications/initialized" -> null;
                default -> throw new AssertionError("Unexpected fixture RPC method");
            };
            if (result!=null)frame(original,"message",JSON.writeValueAsString(Map.of(
                "id",mode==Mode.WRONG_ID?"wrong":document.get("id"),"jsonrpc","2.0","result",result)));
            return empty(202);
        }

        boolean revoke() {
            if (mode==Mode.REVOKE_FAILED) return false;
            revoked=true;
            try {
                for(int i=0;i<paths.length;i++){
                    if(mode!=Mode.BARE_EOF)frame(i,LegacyMcpProbeStreamEnd.EVENT,LegacyMcpProbeStreamEnd.data(AUTH,paths[mode==Mode.CROSS_STREAM_MARKER?1-i:i]));
                    if(mode==Mode.EXTRA_EVENT)frame(i,"message","{}");
                    if(mode==Mode.PARTIAL_TAIL)output[i].write("event: message\n".getBytes(StandardCharsets.US_ASCII));
                    if(mode!=Mode.NO_EOF)output[i].close();
                }
            } catch(IOException failure){throw new IllegalStateException("Fixture could not close",failure);}
            return true;
        }

        void frame(int i,String type,String data) throws IOException {
            output[i].write(("event: "+type+"\ndata: "+data+"\n\n").getBytes(StandardCharsets.UTF_8));
        }
        static LegacyMcpProtectedPreviewProbe.Reply empty(int status) {
            return new LegacyMcpProtectedPreviewProbe.Reply(status,List.of(),new ByteArrayInputStream(new byte[0]));
        }
        static String path(String hex) {return PREFIX+"/messages?session_id="+hex.repeat(64);}
    }
}
