package com.ciic.platform;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Read-only legacy MCP dialogue. The endpoint event is private, scoped to this route and never exposed. */
final class LegacyMcpReadiness {
 private static final int MAX_STREAM_BYTES=65536;
 private static final JsonMapper JSON=JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
  .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
 private final HttpClient client;
 private final Duration timeout;

 LegacyMcpReadiness(HttpClient client,Duration timeout){
  if(client.followRedirects()!=HttpClient.Redirect.NEVER||timeout.isZero()||timeout.isNegative())throw new IllegalArgumentException();
  this.client=client;this.timeout=timeout;
 }

 int check(URI origin,String prefix,String suffix,String key,String revision) throws IOException,InterruptedException {
  return check(origin,prefix,suffix,key,revision,List.of());
 }

 /** On one configured replica, prove rejection on both the entry and the active message endpoint. */
 void verifyProtected(URI origin,String prefix,String suffix,String key,String revision) throws IOException,InterruptedException {
  verifyDenials(origin,prefix,suffix,key,revision,null);
 }

 /** Confirm that no revision still serves the removed entry with an anonymous or formerly valid Key.
  * This is a data-plane supplement to an owned conditional delete and another complete prefix inventory.
  * It is deliberately not a substitute for the active-stream withdrawal witness. */
 void verifyEntryAbsent(URI origin,String prefix,String suffix,String formerKey) throws IOException,InterruptedException {
  validateArguments(origin,prefix,suffix,formerKey);
  URI entry=origin.resolve(prefix+suffix);
  for(var candidate:List.of(Optional.<String>empty(),Optional.of(formerKey))){
   var response=get(entry,candidate.orElse(null));
   try(var body=response.body()){
    if(response.statusCode()!=404||!response.headers().allValues("X-Platform-Revision").isEmpty())throw invalid();
   }
  }
 }

 /** Verify a specifically retired credential while a distinct valid credential keeps the message endpoint live. */
 void verifyRetired(URI origin,String prefix,String suffix,String validKey,String revision,String retiredKey) throws IOException,InterruptedException {
  if(retiredKey==null||retiredKey.isBlank()||retiredKey.equals(validKey))throw new IllegalArgumentException("Missing distinct retired credential");
  verifyDenials(origin,prefix,suffix,validKey,revision,retiredKey);
 }

 private void verifyDenials(URI origin,String prefix,String suffix,String key,String revision,String retiredKey) throws IOException,InterruptedException {
  if(revision==null||revision.isBlank())throw new IllegalArgumentException("Missing publication revision");
  var unregistered="market-legacy-publication-unregistered-"+UUID.randomUUID();
  // Optional.empty means anonymous, not an empty Authorization header.
  List<Optional<String>> denied=retiredKey==null?List.of(Optional.empty(),Optional.of(unregistered))
      :List.of(Optional.empty(),Optional.of(unregistered),Optional.of(retiredKey));
  if(check(origin,prefix,suffix,key,revision,denied)!=200)throw invalid();
 }

 /** A first release may have no application credential available for the post-withdrawal check. */
 RetirementWitness prepareRetirement(URI origin,String prefix,String suffix,String temporaryKey,String revision)
     throws IOException,InterruptedException {
  if(revision==null||revision.isBlank())throw new IllegalArgumentException("Missing publication revision");
  validateArguments(origin,prefix,suffix,temporaryKey);
  String entry=prefix+suffix;
  var response=get(origin.resolve(entry),temporaryKey);
  boolean retained=false;
  try {
   if(response.statusCode()!=200)throw invalid();
   Dialogue dialogue=bounded(()->handshake(response,origin,prefix,entry,temporaryKey,revision,List.of()),timeout.toNanos());
   var witness=new RetirementWitness(origin.resolve(entry),dialogue,response.body(),temporaryKey);
   retained=true;
   return witness;
  } finally { if(!retained)response.body().close(); }
 }

 /** Scoped to one replica and the private target positively verified before withdrawal. Never persist or log it. */
 final class RetirementWitness implements AutoCloseable {
  private final URI entry,target;
  private final InputStream stream;
  private final String temporaryKey;
  private final long created=System.nanoTime();
  private final FutureTask<Void> monitor;
  private volatile boolean closed;
  private RetirementWitness(URI entry,Dialogue dialogue,InputStream stream,String temporaryKey){
   this.entry=entry;this.target=dialogue.target();this.stream=stream;this.temporaryKey=temporaryKey;
   // Keep reading from the same buffered stream so an observed EOF/reset cannot pass as a live witness.
   // Lack of EOF is supplementary evidence, not a replacement for an explicit auth rejection.
   monitor=new FutureTask<>(()->{while(true)dialogue.events().next();});
   Thread.ofVirtual().name("legacy-mcp-retirement-stream").start(monitor);
  }
  private void requireOpen() throws IOException {if(closed||monitor.isDone())throw invalid();}
  void verify() throws IOException,InterruptedException {
   long remaining=Duration.ofSeconds(30).toNanos()-(System.nanoTime()-created);
   requireOpen();
   if(remaining<=0)throw invalid();
   bounded(()->{
    String unknown="market-legacy-publication-unregistered-"+UUID.randomUUID();
    // The same GET stream is still held by this witness. A missing session is not an auth refusal.
    // Check the old key on both endpoints before complementary negative cases.
    for(String key:Arrays.asList(temporaryKey,null,unknown)){
     deny(get(entry,key),temporaryKey.equals(key));
     deny(sendPost(target,key,LegacyMcpProbeMessages.list(UUID.randomUUID().toString())),temporaryKey.equals(key));
     requireOpen();
    }
    return null;
   },Math.min(remaining,timeout.toNanos()));
  }
  @Override public void close() throws IOException {
   if(!closed){closed=true;try{stream.close();}finally{monitor.cancel(true);}}
  }
 }

 private static void validateArguments(URI origin,String prefix,String suffix,String key){
  if(!LegacyMcpRoute.origin(origin)||!LegacyMcpRoute.safePath(prefix)||prefix.equals("/")||prefix.endsWith("/")||!LegacyMcpRoute.safePath(suffix)||suffix.equals("/")
    ||!LegacyMcpRoute.safePath(prefix+suffix)||key==null||key.isBlank())throw new IllegalArgumentException("Invalid legacy MCP probe arguments");
 }

 private int check(URI origin,String prefix,String suffix,String key,String revision,List<Optional<String>> denied) throws IOException,InterruptedException {
  validateArguments(origin,prefix,suffix,key);
  return bounded(()->exchange(origin,prefix,prefix+suffix,key,revision,denied),timeout.toNanos());
 }

 static <T> T bounded(Callable<T> action,long nanos) throws IOException,InterruptedException {
  // HttpRequest.timeout only covers headers when using an InputStream. Also bound waiting for SSE frames.
  var task=new FutureTask<>(action);
  Thread.ofVirtual().name("legacy-mcp-readiness").start(task);
  try{return task.get(nanos,TimeUnit.NANOSECONDS);}
  catch(TimeoutException unavailable){throw new HttpTimeoutException("Legacy MCP readiness deadline exceeded");}
  catch(ExecutionException unavailable){
   // Keep diagnostics useful without attaching HTTP exceptions that might include private targets.
   if(unavailable.getCause() instanceof WithdrawalPending)throw new WithdrawalPending();
   if(unavailable.getCause() instanceof HttpTimeoutException)throw new HttpTimeoutException("Legacy MCP readiness deadline exceeded");
   throw new IOException("Legacy MCP readiness did not complete");
  }
  finally{task.cancel(true);}
 }

 private int exchange(URI origin,String prefix,String entry,String key,String revision,List<Optional<String>> denied) throws IOException,InterruptedException {
  URI entryUri=origin.resolve(entry);
  for(var candidate:denied)deny(get(entryUri,candidate.orElse(null)));
  var response=get(entryUri,key);
  try(var stream=response.body()){
   int status=response.statusCode();
   if(status!=200)return status;
   handshake(response,origin,prefix,entry,key,revision,denied);
   return 200;
  }
 }

 private Dialogue handshake(HttpResponse<InputStream> response,URI origin,String prefix,String entry,String key,String revision,
                       List<Optional<String>> denied) throws IOException,InterruptedException {
  String media=response.headers().firstValue("Content-Type").orElse("").split(";",2)[0].strip();
  if(!media.equalsIgnoreCase("text/event-stream"))throw invalid();
  revision(response,revision);
  var events=new Events(response.body());
  Event endpoint=events.next();
  if(!"endpoint".equals(endpoint.type()))throw invalid();
  URI target=LegacyMcpRoute.messageTarget(origin,prefix,entry,endpoint.data());
  String initialize=UUID.randomUUID().toString();
  post(target,key,revision,LegacyMcpProbeMessages.initialize(initialize));
  JsonNode initialized=result(events,initialize);
  if(!LegacyMcpProbeMessages.VERSION.equals(initialized.path("protocolVersion").asText())||!initialized.path("serverInfo").isObject()
     ||!initialized.path("serverInfo").path("name").isString()||!initialized.path("capabilities").path("tools").isObject())throw invalid();
  post(target,key,revision,LegacyMcpProbeMessages.initialized());
  // A 404 on an expired/wrong session is not auth evidence. Keep this live stream on the positive key.
  for(var candidate:denied)deny(sendPost(target,candidate.orElse(null),LegacyMcpProbeMessages.list(UUID.randomUUID().toString())));
  String list=UUID.randomUUID().toString();
  post(target,key,revision,LegacyMcpProbeMessages.list(list));
  if(!result(events,list).path("tools").isArray())throw invalid();
  return new Dialogue(target,events);
 }

 private record Dialogue(URI target,Events events){}

 private HttpResponse<InputStream> get(URI uri,String key) throws IOException,InterruptedException {
  return client.send(request(uri,key).header("Accept","text/event-stream").GET().build(),HttpResponse.BodyHandlers.ofInputStream());
 }

 /** Only a still-accepted temporary Key is evidence of pending data-plane convergence. */
 static final class WithdrawalPending extends IOException {
  WithdrawalPending(){super("Temporary Key withdrawal has not propagated");}
 }
 private static void deny(HttpResponse<InputStream> response) throws IOException {deny(response,false);}
 private static void deny(HttpResponse<InputStream> response,boolean withdrawing) throws IOException {
  try(var ignored=response.body()){
   int status=response.statusCode();
   if(withdrawing&&(status==200||status==202))throw new WithdrawalPending();
   if(status!=401&&status!=403)throw invalid();
  }
 }

 private HttpRequest.Builder request(URI uri,String key){
  var builder=HttpRequest.newBuilder(uri).timeout(timeout);
  return key==null?builder:builder.header("Authorization","Bearer "+key);
 }

 private void post(URI target,String key,String revision,Map<String,Object> document) throws IOException,InterruptedException {
  // Do not consume an unbounded response body. The corresponding JSON-RPC result arrives only on the original GET.
  var response=sendPost(target,key,document);
  try(var ignored=response.body()){
   if(response.statusCode()!=202)throw invalid();
   revision(response,revision);
  }
 }

 private HttpResponse<InputStream> sendPost(URI target,String key,Map<String,Object> document) throws IOException,InterruptedException {
  return client.send(request(target,key).header("Content-Type","application/json")
   .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(document))).build(),HttpResponse.BodyHandlers.ofInputStream());
 }

 private static void revision(HttpResponse<?> response,String expected) throws IOException {
  if(expected!=null&&!response.headers().allValues("X-Platform-Revision").equals(List.of(expected)))throw invalid();
 }

 static JsonNode result(Events events,String id) throws IOException {
  while(true){
   Event event=events.next();
   if(!"message".equals(event.type()))throw invalid();
   JsonNode payload=JSON.readTree(event.data());
   if(payload==null||!payload.isObject()||!"2.0".equals(payload.path("jsonrpc").asText()))throw invalid();
   if(!payload.has("id")&&payload.path("method").isString()&&!payload.has("result")&&!payload.has("error"))continue;
   if(!id.equals(payload.path("id").asText())||!payload.path("id").isString()||payload.has("error")
     ||payload.has("method")||!payload.path("result").isObject())throw invalid();
   return payload.path("result");
  }
 }


 private static IOException invalid(){return new IOException("Legacy MCP readiness response is invalid");}
 record Event(String type,String data){
  @Override public String toString(){return "Legacy MCP SSE event";}
 }
 static final class Events {
  private final InputStream input;
  private int remaining=MAX_STREAM_BYTES;
  private boolean first=true,skipLineFeed;
  Events(InputStream input){this.input=new BufferedInputStream(input);}
  Event next() throws IOException {
   var event=nextOrEof();
   if(event==null)throw invalid();
   return event;
  }
  Event nextOrEof() throws IOException {
   String type="";var data=new ArrayList<String>();
   boolean partial=false;
   while(remaining>0){
    var bytes=new ByteArrayOutputStream();
    int ch;
    while((ch=read())!='\n'&&ch!='\r'){
     if(ch<0){
      if(partial||bytes.size()!=0)throw invalid();
      return null;
     }
     bytes.write(ch);
    }
    skipLineFeed=ch=='\r';
    String line=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
    if(first){first=false;if(line.startsWith("\uFEFF"))line=line.substring(1);}
    if(line.isEmpty()){
     if(!data.isEmpty())return new Event(type,String.join("\n",data));
     type="";partial=false;continue;
    }
    partial=true;
    int separator=line.indexOf(':');
    String field=separator<0?line:line.substring(0,separator);
    String value=separator<0?"":line.substring(separator+1);
    if(value.startsWith(" "))value=value.substring(1);
    if(field.equals("event"))type=value;
    if(field.equals("data"))data.add(value);
   }
   throw invalid();
  }
  private int read() throws IOException {
   int ch=raw();
   if(!skipLineFeed)return ch;
   skipLineFeed=false;
   return ch=='\n'?raw():ch;
  }
  private int raw() throws IOException {if(remaining<=0)throw invalid();remaining--;return input.read();}
 }
}
