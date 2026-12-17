package com.ciic.platform;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Bounded trial-only streaming transport. Target and identity are supplied by trusted native adapter. */
final class TrialGatewayTransport implements AutoCloseable {
    record Limits(int concurrency,int requestBytes,long responseBytes,Duration duration) {
        Limits {
            if(concurrency<1||concurrency>32||requestBytes<1||requestBytes>16777216||responseBytes<1
                    ||responseBytes>67108864||duration==null||duration.toMillis()<100||duration.toMillis()>300000)
                throw new IllegalArgumentException("Invalid trial transport limits");
        }
    }
    record Outcome(String state,Integer httpStatus,long responseBytes) {}
    interface Sink {
        void headers(int status,Map<String,String> headers)throws IOException;
        void write(byte[] bytes,int offset,int length)throws IOException;
    }
    private static final Set<String> HEADERS=Set.of("authorization","x-platform-trial-context","x-platform-trial-signature","x-platform-session-id","accept","mcp-session-id","mcp-protocol-version","last-event-id");
    private final HttpClient client;
    private final URI origin;
    private final Limits limits;
    private final Semaphore capacity;
    private final ExecutorService readers;
    private final ScheduledExecutorService timer;
    private final Set<Session> sessions=ConcurrentHashMap.newKeySet();
    private final AtomicBoolean closed=new AtomicBoolean();

    TrialGatewayTransport(NativeGatewayConnection nativeConnection,Limits limits){
        this(nativeClient(nativeConnection),URI.create(nativeConnection.gateway),limits);
    }
    private static HttpClient nativeClient(NativeGatewayConnection connection){
        if(!connection.enabled())throw new ApiException(503,"TRIAL_GATEWAY_UNAVAILABLE","试用网关尚未配置");
        return connection.business;
    }
    /** Package-private protocol fixture seam; no request-supplied URLs or TLS bypass. */
    TrialGatewayTransport(HttpClient client,URI origin,Limits limits){
        if(client.followRedirects()!=HttpClient.Redirect.NEVER||client.cookieHandler().isPresent()||client.authenticator().isPresent()
                ||client.proxy().isEmpty()||client.proxy().get().select(origin).isEmpty()
                ||client.proxy().get().select(origin).stream().anyMatch(p->p.type()!=java.net.Proxy.Type.DIRECT))
            throw new IllegalArgumentException("Trial redirects cookies authenticators and proxies must be disabled");
        String host=origin.getHost();
        if(host==null||origin.getUserInfo()!=null||origin.getRawQuery()!=null||origin.getFragment()!=null||!origin.getRawPath().isEmpty()
                ||!("https".equals(origin.getScheme())||("http".equals(origin.getScheme())&&"127.0.0.1".equals(host))))
            throw new IllegalArgumentException("Invalid trial gateway origin");
        this.client=client;this.origin=origin;this.limits=limits;capacity=new Semaphore(limits.concurrency());
        readers=new ThreadPoolExecutor(limits.concurrency(),limits.concurrency(),0,TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(limits.concurrency()),named("trial-stream"),new ThreadPoolExecutor.AbortPolicy());
        timer=Executors.newSingleThreadScheduledExecutor(named("trial-deadline"));
    }
    private static ThreadFactory named(String prefix){return task->{var thread=new Thread(task,prefix);thread.setDaemon(true);return thread;};}

    Session open(String path,String method,String contentType,byte[] request,Map<String,String> trustedHeaders,Sink sink){
        return open(path,method,contentType,request,trustedHeaders,sink,false);
    }
    Session open(String path,String method,String contentType,byte[] request,Map<String,String> trustedHeaders,Sink sink,boolean published){
        Objects.requireNonNull(sink);
        if(published)PublishedTrial.path(path);
        if(path==null||!published&&!path.matches("/_platform_trial/[A-Za-z0-9_-]{1,64}(?:/v1/chat/completions)?")
                ||!Set.of("GET","POST").contains(method==null?"":method)||request==null||trustedHeaders==null
                ||("GET".equals(method)&&request.length!=0)||!safe(contentType,256))throw invalid();
        if(request.length>limits.requestBytes())throw new ApiException(413,"TRIAL_REQUEST_TOO_LARGE","请求超过试用上限");
        var names=new HashSet<String>();
        for(var h:trustedHeaders.entrySet())if(h.getKey()==null||!HEADERS.contains(h.getKey().toLowerCase(Locale.ROOT))
                ||!names.add(h.getKey().toLowerCase(Locale.ROOT))||!safe(h.getValue(),8192))throw invalid();
        if(!"GET".equals(method)&&names.contains("last-event-id"))throw invalid();
        var builder=HttpRequest.newBuilder(origin.resolve(path)).timeout(limits.duration()).header("Content-Type",contentType);
        trustedHeaders.forEach(builder::header);
        if(closed.get())throw new ApiException(503,"TRIAL_TRANSPORT_CLOSED","试用传输已停止");
        if(!capacity.tryAcquire())throw new ApiException(429,"TRIAL_CONCURRENCY_LIMIT","试用并发已达上限");
        var session=new Session(sink);sessions.add(session);
        if(closed.get()){session.finish("CANCELLED");throw new ApiException(503,"TRIAL_TRANSPORT_CLOSED","试用传输已停止");}
        try{
            builder.method(method,request.length==0?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofByteArray(request.clone()));
            var deadline=timer.schedule(()->session.finish("TIMED_OUT"),limits.duration().toMillis(),TimeUnit.MILLISECONDS);
            session.deadline.set(deadline);if(session.done.get())deadline.cancel(false);
            var pending=client.sendAsync(builder.build(),HttpResponse.BodyHandlers.ofInputStream());session.pending.set(pending);
            if(session.done.get())pending.cancel(true);
            pending.whenComplete((response,error)->{
                if(error!=null){Throwable reason=error instanceof CompletionException?error.getCause():error;session.finish(reason instanceof HttpTimeoutException?"TIMED_OUT":"TRANSPORT_FAILED");return;}
                session.status=response.statusCode();session.body.set(response.body());
                if(session.done.get()){session.closeBody();return;}
                try{readers.execute(()->session.copy(response));}catch(RejectedExecutionException e){session.finish("CANCELLED");}
            });
        }catch(RuntimeException e){session.finish("TRANSPORT_FAILED");}
        return session;
    }
    private static boolean safe(String value,int max){return value!=null&&!value.isBlank()&&value.length()<=max&&value.chars().allMatch(c->c>=32&&c!=127);}
    private static ApiException invalid(){return new ApiException(422,"INVALID_TRIAL_REQUEST","试用方法、路径、正文或可信请求头无效");}
    int active(){return sessions.size();}
    @Override public void close(){
        if(!closed.compareAndSet(false,true))return;
        for(var session:sessions)session.finish("CANCELLED");
        readers.shutdownNow();timer.shutdownNow();
    }

    final class Session implements AutoCloseable {
        private final Sink sink;
        private final AtomicBoolean done=new AtomicBoolean();
        private final AtomicReference<CompletableFuture<HttpResponse<InputStream>>> pending=new AtomicReference<>();
        private final AtomicReference<InputStream> body=new AtomicReference<>();
        private final AtomicReference<ScheduledFuture<?>> deadline=new AtomicReference<>();
        private final CompletableFuture<Outcome> completion=new CompletableFuture<>();
        private final AtomicLong bytes=new AtomicLong();
        private volatile Integer status;
        Session(Sink sink){this.sink=sink;}
        CompletableFuture<Outcome> completion(){return completion.copy();}
        @Override public void close(){finish("CANCELLED");}
        private void closeBody(){var stream=body.getAndSet(null);if(stream!=null)try{stream.close();}catch(IOException|RuntimeException ignored){}}
        private void finish(String state){
            if(!done.compareAndSet(false,true))return;
            var scheduled=deadline.get();if(scheduled!=null)scheduled.cancel(false);
            var future=pending.get();if(future!=null&&!future.isDone())future.cancel(true);
            closeBody();sessions.remove(this);capacity.release();
            completion.complete(new Outcome(state,status,bytes.get()));
        }
        private void copy(HttpResponse<InputStream> response){
            try{
                if(done.get())return;
                String type=response.headers().firstValue("Content-Type").filter(t->safe(t,256)).orElse("application/octet-stream");
                var responseHeaders=new LinkedHashMap<String,String>();responseHeaders.put("Content-Type",type);response.headers().firstValue("Mcp-Session-Id").filter(McpTrialSessions::sid).ifPresent(value->responseHeaders.put("Mcp-Session-Id",value));
                try{sink.headers(response.statusCode(),Collections.unmodifiableMap(responseHeaders));}catch(IOException e){finish("DELIVERY_FAILED");return;}
                var input=body.get();if(input==null)return;
                byte[] buffer=new byte[16384];int count;
                while(!done.get()&&(count=input.read(buffer))!=-1){
                    if(done.get())return;
                    if(bytes.get()+count>limits.responseBytes()){finish("RESPONSE_LIMIT");return;}
                    bytes.addAndGet(count);
                    try{sink.write(buffer,0,count);}catch(IOException e){finish("DELIVERY_FAILED");return;}
                }
                if(!done.get())finish(response.statusCode()>=200&&response.statusCode()<300?"SUCCEEDED":"UPSTREAM_ERROR");
            }catch(IOException e){finish("TRANSPORT_FAILED");}catch(RuntimeException e){finish("TRANSPORT_FAILED");}
            finally{closeBody();}
        }
    }
}
