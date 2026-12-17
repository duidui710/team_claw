package com.ciic.platform.storage;

import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.file.*;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Test substitute, NOT an Alibaba OSS release. Only local path-style V1 object operations. */
public final class LocalOssFixture implements AutoCloseable {
 public static final String ACCESS="local-review-access", SECRET="local-review-secret";
 private final Path directory;
 private HttpServer server;
 private java.util.concurrent.ExecutorService executor;
 public volatile boolean failWrites, failDeletes;
 public LocalOssFixture(Path directory) throws Exception {
  this.directory=directory; Files.createDirectories(directory);
  Files.setPosixFilePermissions(directory,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
 }
 public void start(int port) throws Exception {
  server=HttpServer.create(new InetSocketAddress("127.0.0.1",port),16);
  executor=java.util.concurrent.Executors.newFixedThreadPool(4);server.setExecutor(executor);
  server.createContext("/", exchange->{
   try {
    String method=exchange.getRequestMethod(),path=exchange.getRequestURI().getRawPath();
    var headers=exchange.getRequestHeaders();
    String date=headers.getFirst("Date"),type=Objects.toString(headers.getFirst("Content-Type"),"");
    String md5=Objects.toString(headers.getFirst("Content-MD5"),"");
    var canonical=new TreeMap<String,String>();
    headers.forEach((name,values)->{if(name.toLowerCase(Locale.ROOT).startsWith("x-oss-"))canonical.put(name.toLowerCase(Locale.ROOT),String.join(",",values).trim());});
    StringBuilder text=new StringBuilder(method+"\n"+md5+"\n"+type+"\n"+(canonical.containsKey("x-oss-date")?"":Objects.toString(date,""))+"\n");
    canonical.forEach((name,value)->text.append(name).append(':').append(value).append('\n'));text.append(path);
    Mac mac=Mac.getInstance("HmacSHA1");mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8),"HmacSHA1"));
    String expected="OSS "+ACCESS+":"+Base64.getEncoder().encodeToString(mac.doFinal(text.toString().getBytes(StandardCharsets.UTF_8)));
    String actual=Objects.toString(headers.getFirst("Authorization"),"");
    boolean fresh=false;
    try {var when=java.time.ZonedDateTime.parse(Objects.toString(date,""),java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();fresh=Math.abs(java.time.Duration.between(when,java.time.Instant.now()).getSeconds())<=900;}catch(Exception ignored){}
    int status=200;byte[] reply=new byte[0];String error="";
    if(!fresh||!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),actual.getBytes(StandardCharsets.UTF_8))){status=403;error="SignatureDoesNotMatch";}
    else if(exchange.getRequestURI().getRawQuery()!=null||!path.matches("/fixture-bucket/test-content/[a-f0-9]{64}")){status=400;error="InvalidArgument";}
    else {
     Path target=directory.resolve(path.substring(path.lastIndexOf('/')+1));
     switch(method){
      case "PUT" -> {
       byte[] body=exchange.getRequestBody().readNBytes(128*1024+1);
       if(body.length>128*1024){status=400;error="EntityTooLarge";}
       else if(failWrites||Files.exists(directory.resolve("fail-writes"))){status=503;error="ServiceUnavailable";}
       else {
        Path temp=Files.createTempFile(directory,"pending-",".tmp");
        try {Files.setPosixFilePermissions(temp,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
         Files.write(temp,body);try(var channel=FileChannel.open(temp,StandardOpenOption.WRITE)){channel.force(true);}
         Files.move(temp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
         try(var channel=FileChannel.open(directory,StandardOpenOption.READ)){channel.force(true);}
        }finally{Files.deleteIfExists(temp);}
        exchange.getResponseHeaders().set("ETag","\""+HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(body))+"\"");
       }
      }
      case "GET" -> {if(Files.exists(target))reply=Files.readAllBytes(target);else{status=404;error="NoSuchKey";}}
      case "DELETE" -> {if(failDeletes||Files.exists(directory.resolve("fail-deletes"))){status=503;error="ServiceUnavailable";}else{Files.deleteIfExists(target);try(var channel=FileChannel.open(directory,StandardOpenOption.READ)){channel.force(true);}status=204;}}
      default -> {status=405;error="MethodNotAllowed";}
     }
    }
    if(status>=400){reply=("<Error><Code>"+error+"</Code><Message>local fixture</Message><RequestId>local-review</RequestId></Error>").getBytes(StandardCharsets.UTF_8);exchange.getResponseHeaders().set("Content-Type","application/xml");}
    exchange.getResponseHeaders().set("x-oss-request-id","local-review");
    exchange.sendResponseHeaders(status,reply.length==0?-1:reply.length);exchange.getResponseBody().write(reply);
   } catch(Exception e){try{exchange.sendResponseHeaders(500,-1);}catch(Exception ignored){}}
   finally{exchange.close();}
  });server.start();
 }
 public URI endpoint(){return URI.create("http://127.0.0.1:"+server.getAddress().getPort());}
 public long objectCount() throws Exception {try(var files=Files.list(directory)){return files.filter(p->p.getFileName().toString().matches("[a-f0-9]{64}")).count();}}
 public void close(){if(server!=null){server.stop(0);server=null;}if(executor!=null){executor.shutdownNow();executor=null;}}
 public static void main(String[] args) throws Exception {
  if(args.length!=1||!args[0].equals("--synthetic-review"))throw new IllegalArgumentException("Synthetic-only launcher");
  var fixture=new LocalOssFixture(Path.of("runtime/oss-chain-review/objects"));fixture.start(18873);
  Runtime.getRuntime().addShutdownHook(new Thread(fixture::close));
  System.out.println("Local OSS protocol substitute listening on 127.0.0.1:18873; not Alibaba OSS release");
 }
}
