package com.ciic.platform;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Verifies the private preview dialogue, not deployment identity or route-wide protection.
 * Only a deployment-attested, per-replica transport may implement Wire in the publisher. */
final class LegacyMcpProtectedPreviewProbe {
    private static final String PREFIX="/mcp-servers/"+LegacyMcpIngress.PREVIEW_NAME_PREFIX;
    private static final String MESSAGES="/messages?session_id=";
    private static final Duration MAX_TIME=Duration.ofSeconds(30); // less than the owner stream lifetime
    private final Wire wire;
    private final Duration deadline;

    @FunctionalInterface interface Wire {
        /** One request to a fixed replica with the independently verified public authority. No redirects,
         * retries or alternate targets. A null document denotes GET, otherwise send only that JSON. */
        Reply send(URI replica,String path,String authorization,Map<String,Object> document) throws IOException,InterruptedException;
    }

    record Reply(int status,List<String> contentTypes,InputStream body) implements AutoCloseable {
        Reply { contentTypes=List.copyOf(contentTypes); java.util.Objects.requireNonNull(body); }
        @Override public void close() throws IOException { body.close(); }
        @Override public String toString(){return "Legacy MCP protected preview response";}
    }

    LegacyMcpProtectedPreviewProbe(Wire wire,Duration deadline) {
        if (deadline.isZero()||deadline.isNegative()||deadline.compareTo(MAX_TIME)>0) throw new IllegalArgumentException();
        this.wire=java.util.Objects.requireNonNull(wire);
        this.deadline=deadline;
    }

    /** No success outcome if the revoke did not commit, the owner did not mark and finish both
     * original streams, or either replica still accepts either endpoint. The executor remains
     * responsible for retiring a permit after failures and for checking independent route protection. */
    void verify(List<URI> replicas,LegacyMcpRoute preview,LegacyMcpReleaseProbePermit.Permit permit,
                Runnable checkLease,BooleanSupplier revoke) throws IOException,InterruptedException {
        var pair=List.copyOf(replicas);
        if (pair.size()!=2||pair.stream().anyMatch(r->!LegacyMcpRoute.origin(r)||!"https".equals(r.getScheme()))
            ||(pair.getFirst().getHost().equalsIgnoreCase(pair.getLast().getHost())&&port(pair.getFirst())==port(pair.getLast()))
            || preview==null || !preview.publicPrefix().matches(PREFIX+"[a-f0-9]{32}") || !LegacyMcpRoute.safePath(preview.publicSsePath())
            || permit==null || permit.authorization()==null || !permit.authorization().matches("Bearer mp-[A-Za-z0-9_-]{43}"))
            throw new IllegalArgumentException("Invalid protected preview probe scope");
        LegacyMcpReadiness.bounded(()->{
            String auth=permit.authorization();
            var first=pair.getFirst();var second=pair.getLast();
            try (var a=send(first,preview.publicSsePath(),auth,null,checkLease);
                 var b=send(second,preview.publicSsePath(),auth,null,checkLease)) {
                var fromA=endpoint(a,first,preview);
                var fromB=endpoint(b,second,preview);
                if (fromA.path().equals(fromB.path())) throw invalid();
                dialogue(fromA,second,auth,checkLease);
                dialogue(fromB,first,auth,checkLease);
                checkLease.run();
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                if (!revoke.getAsBoolean()) throw invalid();
                checkLease.run();
                end(fromA,auth);end(fromB,auth);
                for (var replica:pair) {
                    denied(replica,preview.publicSsePath(),auth,null,checkLease);
                    // Both formerly live sessions must be rejected on both replica paths.
                    denied(replica,fromA.path(),auth,LegacyMcpProbeMessages.list(id()),checkLease);
                    denied(replica,fromB.path(),auth,LegacyMcpProbeMessages.list(id()),checkLease);
                }
                checkLease.run();
                return null;
            }
        },deadline.toNanos());
    }

    private static int port(URI origin){return origin.getPort()==-1?443:origin.getPort();}

    private record Stream(String path,LegacyMcpReadiness.Events frames) {
        @Override public String toString(){return "Legacy MCP protected preview stream";}
    }

    private static Stream endpoint(Reply reply,URI replica,LegacyMcpRoute route) throws IOException {
        if (reply.status()!=200 || reply.contentTypes().size()!=1
            || !reply.contentTypes().getFirst().split(";",2)[0].strip().equalsIgnoreCase("text/event-stream")) throw invalid();
        var events=new LegacyMcpReadiness.Events(reply.body());
        var endpoint=events.next();
        if (!"endpoint".equals(endpoint.type())) throw invalid();
        // This owner always emits a relative, canonical private session path, never an absolute URI.
        var prefix=route.publicPrefix()+MESSAGES;
        if (!endpoint.data().startsWith(prefix)||!endpoint.data().substring(prefix.length()).matches("[a-f0-9]{64}")) throw invalid();
        LegacyMcpRoute.messageTarget(replica,route.publicPrefix(),route.publicSsePath(),endpoint.data());
        return new Stream(endpoint.data(),events);
    }

    private void dialogue(Stream stream,URI other,String auth,Runnable fence) throws IOException,InterruptedException {
        String initialize=id();
        post(other,stream.path(),auth,LegacyMcpProbeMessages.initialize(initialize),fence);
        var initialized=LegacyMcpReadiness.result(stream.frames(),initialize);
        if (!LegacyMcpProbeMessages.VERSION.equals(initialized.path("protocolVersion").asText())
            || !initialized.path("serverInfo").path("name").isString()
            || !initialized.path("capabilities").path("tools").isObject()) throw invalid();
        post(other,stream.path(),auth,LegacyMcpProbeMessages.initialized(),fence);
        String list=id();
        post(other,stream.path(),auth,LegacyMcpProbeMessages.list(list),fence);
        if(!LegacyMcpReadiness.result(stream.frames(),list).path("tools").isArray()) throw invalid();
    }

    private static void end(Stream stream,String auth) throws IOException {
        if (!LegacyMcpProbeStreamEnd.matches(auth,stream.path(),stream.frames().next())
            || stream.frames().nextOrEof()!=null) throw invalid();
    }

    private void post(URI replica,String path,String auth,Map<String,Object> document,Runnable fence)
        throws IOException,InterruptedException {
        try (var response=send(replica,path,auth,document,fence)) {
            if (response.status()!=202) throw invalid();
        }
    }

    private void denied(URI replica,String path,String auth,Map<String,Object> document,Runnable fence)
        throws IOException,InterruptedException {
        try (var response=send(replica,path,auth,document,fence)) {
            if (response.status()!=401&&response.status()!=403) throw invalid();
        }
    }

    private Reply send(URI replica,String path,String auth,Map<String,Object> document,Runnable fence)
        throws IOException,InterruptedException {
        fence.run();
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        var reply=wire.send(replica,path,auth,document);
        try { fence.run(); }
        catch (RuntimeException failure) { try (reply) { throw failure; } }
        return reply;
    }

    private static IOException invalid(){return new IOException("Protected preview dialogue was not verified");}
    private static String id(){return UUID.randomUUID().toString();}
}
