package com.ciic.platform;

import java.nio.file.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/** Explicit private synthetic fixture, never a REST endpoint or production identity source. */
public final class NativeTrialTransportReview {
 public static void main(String[] args)throws Exception{
  Path file=Path.of(args[0]).toAbsolutePath();if(!file.getFileName().toString().equals("request.private.json")||!file.toString().contains("/ai-platform-backend/runtime/trial-native-"))throw new IllegalArgumentException("Isolated fixture required");
  var json=tools.jackson.databind.json.JsonMapper.builder().build();var input=json.readValue(Files.readString(file),Map.class);
  String path=(String)input.get("path");var a=new TrialPermissions.Admission((String)input.get("callId"),(String)input.get("startedAt"),"synthetic-permission",(String)input.get("userId"),(String)input.get("capabilityId"),(String)input.get("interfaceId"),(String)input.get("revisionId"),"/formal",CapturePlans.Protocol.MODEL,2097152);
  var headers=new HashMap<>(new TrialGatewayContext((String)input.get("signingKey")).headers(a,path,"POST","session",Instant.now()));headers.put("Authorization","Bearer "+input.get("gatewayKey"));
  byte[] body=((String)input.get("body")).getBytes(StandardCharsets.UTF_8);var first=new CountDownLatch(1);var bytes=new AtomicLong();var digest=MessageDigest.getInstance("SHA-256");
  var sink=new TrialGatewayTransport.Sink(){public void headers(int code,Map<String,String> h){}public void write(byte[] b,int o,int n){digest.update(b,o,n);bytes.addAndGet(n);first.countDown();}};
  try(var client=NativeGatewayConnection.client(null);var transport=new TrialGatewayTransport(client,URI.create("http://127.0.0.1:18322"),new TrialGatewayTransport.Limits(1,2097152,67108864,Duration.ofSeconds(10)))){
   var session=transport.open(path,"POST","application/json",body,headers,sink);
   if(Boolean.TRUE.equals(input.get("cancelAfterFirst"))){if(!first.await(5,TimeUnit.SECONDS))throw new IllegalStateException("Synthetic stream did not start");session.close();}
   var result=session.completion().get(12,TimeUnit.SECONDS);
   System.out.println(json.writeValueAsString(Map.of("state",result.state(),"httpStatus",result.httpStatus()==null?0:result.httpStatus(),"responseBytes",bytes.get(),"responseSHA256",HexFormat.of().formatHex(digest.digest()))));
  }
 }
}
