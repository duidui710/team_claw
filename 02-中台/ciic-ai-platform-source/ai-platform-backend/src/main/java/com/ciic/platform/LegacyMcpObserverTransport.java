package com.ciic.platform;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import java.util.function.Supplier;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Private transport shared by the read-only witnesses. Never follows redirects. */
final class LegacyMcpObserverTransport {
 static final Pattern HEX=Pattern.compile("[0-9a-f]{64}");
 static final JsonMapper JSON=JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
  .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
 static final int LIMIT=4096;
 private final URI endpoint;
 private final Path tokenFile;
 private final HttpClient http;
 private static final SecureRandom RANDOM=new SecureRandom();
 static String nonce(){byte[] bytes=new byte[32];RANDOM.nextBytes(bytes);return HexFormat.of().formatHex(bytes);}
 LegacyMcpObserverTransport(boolean allowed,String nativeApi,String gateway,String origin,String ca,String token,String path){
  if(origin.isBlank()&&ca.isBlank()&&token.isBlank()){endpoint=null;http=null;tokenFile=null;return;}
  try{
   var uri=URI.create(origin);tokenFile=Path.of(token);
   if(!allowed||!"https".equals(uri.getScheme())||uri.getHost()==null||uri.getRawUserInfo()!=null||uri.getPort()==0
     ||uri.getPort()>65535||uri.getRawAuthority().endsWith(":")||!uri.getRawPath().isEmpty()
     ||uri.getRawQuery()!=null||uri.getRawFragment()!=null||!tokenFile.isAbsolute()||ca.isBlank()
     ||sameAuthority(uri,nativeApi)||sameAuthority(uri,gateway))throw new IllegalArgumentException();
   http=NativeGatewayConnection.client(NativeGatewayConnection.trust(ca));endpoint=uri.resolve(path);
  }catch(RuntimeException invalid){throw new IllegalArgumentException("Invalid private legacy MCP observer settings");}
 }
 private static boolean sameAuthority(URI a,String other){
  var b=URI.create(other);
  return b.getHost()!=null&&a.getHost().equalsIgnoreCase(b.getHost())&&(a.getPort()<0?443:a.getPort())==
    (b.getPort()<0?("https".equals(b.getScheme())?443:80):b.getPort());
 }
 boolean enabled(){return endpoint!=null;}
 HttpResponse<byte[]> post(Map<String,Object> challenge,Supplier<ApiException> unavailable){
  return post(challenge,unavailable,Duration.ofSeconds(14));
 }
 HttpResponse<byte[]> post(Map<String,Object> challenge,Supplier<ApiException> unavailable,Duration timeout){
  if(!enabled())throw unavailable.get();
  CompletableFuture<HttpResponse<byte[]>> exchange=null;
  try{
   var request=HttpRequest.newBuilder(endpoint).timeout(timeout).header("Content-Type","application/json")
    .header("Authorization","Bearer "+token()).POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(challenge))).build();
   exchange=http.sendAsync(request,ignored->new BoundedBody());
   return exchange.get(timeout.toMillis(),TimeUnit.MILLISECONDS);
  }catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw unavailable.get();}
   catch(IOException|ExecutionException|TimeoutException invalid){throw unavailable.get();}
  finally{if(exchange!=null&&!exchange.isDone())exchange.cancel(true);}
 }
 static boolean jsonOk(HttpResponse<?> response){return response.statusCode()==200&&
  response.headers().allValues("Content-Type").equals(List.of("application/json"));}
 private String token()throws IOException{
  try(var input=Files.newInputStream(tokenFile)){
   var bytes=input.readNBytes(129);
   var token=new String(bytes,StandardCharsets.US_ASCII).strip();
   if(bytes.length>128||!HEX.matcher(token).matches())throw new IOException();
   return token;
  }
 }
 private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
  final CompletableFuture<byte[]> result=new CompletableFuture<>();
  final ByteArrayOutputStream out=new ByteArrayOutputStream();
  Flow.Subscription source;
  public CompletionStage<byte[]> getBody(){return result;}
  public void onSubscribe(Flow.Subscription subscription){source=subscription;source.request(1);}
  public void onNext(List<ByteBuffer> parts){
   for(var bytes:parts){
    if(bytes.remaining()>LIMIT-out.size()){source.cancel();result.completeExceptionally(new IOException());return;}
    var chunk=new byte[bytes.remaining()];bytes.get(chunk);out.writeBytes(chunk);
   }
   source.request(1);
  }
  public void onError(Throwable error){result.completeExceptionally(new IOException());}
  public void onComplete(){result.complete(out.toByteArray());}
 }
}
