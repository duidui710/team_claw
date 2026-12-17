package com.ciic.platform;

import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Management-only native API adapter. It never participates in business request forwarding. */
@Component
public final class NativeCredentialGateway {
 private final boolean enabled;
 private final KubernetesCredentialGateway kubernetes;
 private final String base,username,password,probeRoute;
 private final Set<String> applications;
 private final List<String> verificationUrls;
 private final CookieManager cookies=new CookieManager(null,CookiePolicy.ACCEPT_ORIGINAL_SERVER);
 private final JsonMapper json=JsonMapper.builder().build();
 private final HttpClient http;
 NativeCredentialGateway(KubernetesCredentialGateway kubernetes,@Value("${platform.credential-gateway.enabled:false}") boolean enabled,
  @Value("${platform.credential-gateway.console-url:}") String base,
  @Value("${platform.credential-gateway.username:}") String username,
  @Value("${platform.credential-gateway.password:}") String password,
  @Value("${platform.credential-gateway.applications:}") String applications,
  @Value("${platform.credential-gateway.verification-urls:}") String urls,
  @Value("${platform.credential-gateway.probe-route:}") String route){
  this.kubernetes=kubernetes;this.enabled=enabled;this.base=base.replaceAll("/+$","");this.username=username;this.password=password;this.probeRoute=route;
  this.applications=new HashSet<>(Arrays.stream(applications.split(",")).filter(s->!s.isBlank()).toList());
  verificationUrls=Arrays.stream(urls.split(",")).filter(s->!s.isBlank()).toList();
  if(enabled&&kubernetes.enabled)throw new IllegalArgumentException("Choose one credential adapter");
  if(enabled&&(this.applications.isEmpty()||verificationUrls.isEmpty()||base.isBlank()||route.isBlank()))throw new IllegalArgumentException("Native credential configuration incomplete");
  http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).cookieHandler(cookies).proxy(new ProxySelector(){
   public List<Proxy> select(URI uri){return List.of(Proxy.NO_PROXY);}
   public void connectFailed(URI uri,SocketAddress address,java.io.IOException error){}
  }).build();
 }
 public boolean enabled(){return enabled||kubernetes.enabled;}
 public boolean automaticApplications(){return kubernetes.enabled&&kubernetes.automatic;}
 public Set<String> applications(){return Set.copyOf(kubernetes.enabled?kubernetes.applications:applications);}
 static String consumer(String app){return "platform-"+app.replace("app-","");}
 private ApiException unavailable(){return new ApiException(503,"GATEWAY_VERIFICATION_UNAVAILABLE","原生凭据写入或确认尚未完成");}
 @SuppressWarnings("unchecked") private Map<String,Object> api(String path,String method,Object body,boolean absentAllowed)throws Exception{
  var b=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(3)).header("Content-Type","application/json");
  b.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
  var response=http.send(b.build(),HttpResponse.BodyHandlers.ofString());
  if(absentAllowed&&response.statusCode()==404)return null;
  if(response.statusCode()<200||response.statusCode()>=300)throw unavailable();
  if(response.body().isBlank())return Map.of();
  var envelope=json.readValue(response.body(),Map.class);
  Object data=envelope.get("data");
  if(path.equals("/session/login"))return envelope;
  if(!(data instanceof Map)){
   if(envelope.containsKey("name")&&envelope.containsKey("credentials"))return envelope;
   throw unavailable();
  }
  return (Map<String,Object>)data;
 }
 private int probe(String url,String key)throws Exception{
  var b=HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3)).header("Content-Type","application/json");
  if(key!=null)b.header("Authorization","Bearer "+key);
  return http.send(b.POST(HttpRequest.BodyPublishers.ofString("{\"input\":\"credential-verification\"}")).build(),HttpResponse.BodyHandlers.discarding()).statusCode();
 }
 private boolean matches(Map<String,Object> consumer,List<String> expected){
  if(!(consumer.get("credentials") instanceof List<?> credentials)||credentials.size()!=1||!(credentials.getFirst() instanceof Map<?,?> credential))return false;
  if(!(credential.get("values") instanceof List<?> values))return false;
  return "key-auth".equals(credential.get("type"))&&"BEARER".equals(credential.get("source"))&&values.size()==expected.size()&&new HashSet<>(values).equals(new HashSet<>(expected));
 }
 /** Fixed verification targets are explicitly configured; this is not dynamic replica discovery. */
 @SuppressWarnings("unchecked") public synchronized boolean reconcileAndVerify(String app,String current,String previous,boolean overlap){
  if(kubernetes.enabled)return kubernetes.reconcileAndVerify(app,current,previous,overlap);
  if(!enabled||!applications.contains(app))throw unavailable();
  String name=consumer(app);List<String> values=new ArrayList<>();values.add(current);if(overlap&&previous!=null)values.add(previous);
  try{
   api("/session/login","POST",Map.of("username",username,"password",password,"autoLogin",false),false);
   var nativeConsumer=api("/v1/consumers/"+name,"GET",null,true);
   Map<String,Object> target=Map.of("name",name,"credentials",List.of(Map.of("type","key-auth","source","BEARER","values",values)));
   if(nativeConsumer==null||!matches(nativeConsumer,values))api(nativeConsumer==null?"/v1/consumers":"/v1/consumers/"+name,nativeConsumer==null?"POST":"PUT",target,false);
   var readback=api("/v1/consumers/"+name,"GET",null,false);
   if(!matches(readback,values))return false;
   var route=api("/v1/routes/"+probeRoute,"GET",null,false);var auth=(Map<String,Object>)route.get("authConfig");
   if(auth==null||!Boolean.TRUE.equals(auth.get("enabled"))||!((List<?>)auth.getOrDefault("allowedConsumers",List.of())).contains(name)||!((List<?>)auth.getOrDefault("allowedCredentialTypes",List.of())).equals(List.of("key-auth")))return false;
   for(String url:verificationUrls){
    if(probe(url,null)!=401||probe(url,"invalid-"+UUID.randomUUID())!=401||probe(url,current)!=200)return false;
    if(previous!=null&&probe(url,previous)!=(overlap?200:401))return false;
   }
   return true;
  }catch(InterruptedException e){Thread.currentThread().interrupt();throw unavailable();}
  catch(Exception e){throw unavailable();}
  finally{cookies.getCookieStore().removeAll();}
 }
}
