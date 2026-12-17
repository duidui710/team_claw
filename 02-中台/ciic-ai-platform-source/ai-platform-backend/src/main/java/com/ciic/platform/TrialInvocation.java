package com.ciic.platform;
import java.util.*;
import java.time.*;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;

/** Trial-only admission and bounded transport; never called by formal gateway traffic. */
@Service
final class TrialInvocation {
 record Dispatch(TrialPermissions.Admission admission,String targetId,Map<String,Object> context){}
 record Request(String method,InterfaceContracts.Wire wire){}
 final CapabilityCatalog catalog;final TrialPermissions permissions;final NativeGatewayConnection nativeConnection;
 @Value("${platform.trial.enabled:false}") boolean enabled;
 @Value("${platform.trial.capture-key:}") String publishedCaptureKey="";
 private TrialGatewayTransport transport;
 private final java.util.concurrent.Semaphore intake=new java.util.concurrent.Semaphore(4);
 final class Intake implements AutoCloseable {private final java.util.concurrent.atomic.AtomicBoolean released=new java.util.concurrent.atomic.AtomicBoolean();public void close(){if(released.compareAndSet(false,true))intake.release();}}
 Intake acquireIntake(){requireEnabled();if(!intake.tryAcquire())throw new ApiException(429,"TRIAL_CONCURRENCY_LIMIT","试用请求处理已达到上限");return new Intake();}
 TrialInvocation(CapabilityCatalog catalog,TrialPermissions permissions,NativeGatewayConnection nativeConnection){this.catalog=catalog;this.permissions=permissions;this.nativeConnection=nativeConnection;}
 @jakarta.annotation.PostConstruct void initialize(){if(enabled&&nativeConnection.enabled())transport=new TrialGatewayTransport(nativeConnection,new TrialGatewayTransport.Limits(4,16777216,67108864,Duration.ofSeconds(60)));}
 @jakarta.annotation.PreDestroy void close(){if(transport!=null)transport.close();}
 void requireEnabled(){if(!enabled||transport==null)throw new ApiException(503,"TRIAL_INVOCATION_UNAVAILABLE","试用调用尚未启用");}
 byte[] modelBody(String actor,Map<String,Object> permit,byte[] body,boolean chat){
  return request(actor,permit,body,chat).wire().body();
 }
 Request request(String actor,Map<String,Object> permit,byte[] body,boolean chat){
  var formal=PublishedTrial.isPermit(permit);
  CapabilityModels.Interface entry;
  MarketCapabilities.NativeTrialSource source=null;
  CapturePlans.Protocol protocol;
  if(formal){
   entry=permissions.formalInterface(permit);protocol=entry.protocol();
  }else{
   var rows=catalog.db.queryForList("""
       SELECT t.capability_id,t.interface_id,JSON_UNQUOTE(JSON_EXTRACT(t.snapshot_json,'$.protocol')) AS protocol,
              r.snapshot_json AS published_snapshot
       FROM trial_gateway_revision t JOIN capability_revision r ON r.id=t.capability_revision_id
       WHERE t.id=?
       """,permit.get("trialGatewayRevisionId"));
   if(rows.isEmpty())throw new ApiException(409,"TRIAL_TARGET_STALE","试用目标不可用");
   var target=rows.getFirst();
   protocol=CapturePlans.Protocol.valueOf((String)target.get("protocol"));
   if(!protocol.selectsModel()&&!protocol.isHttp()){
    if(chat)throw new ApiException(422,"INVALID_TRIAL_CHAT","当前接口不支持文字对话试用。");
    return new Request("POST",new InterfaceContracts.Wire("application/json",body));
   }
   String cap=(String)target.get("capability_id"),iface=(String)target.get("interface_id");
   source=permissions.nativeSource(actor,cap,iface);
   entry=source!=null?source.declaration():CapabilityModels.decode((String)target.get("published_snapshot")).interfaces().stream()
        .filter(i->iface.equals(i.interfaceId())).findFirst()
        .orElseThrow(()->new ApiException(409,"TRIAL_TARGET_STALE","试用目标不可用"));
  }
  if(protocol.realtime())throw new ApiException(422,"TRIAL_WEBSOCKET_REQUIRED","实时接口使用 WebSocket 试用");
  if(!protocol.selectsModel()&&!protocol.isHttp()){
   if(chat)throw new ApiException(422,"INVALID_TRIAL_CHAT","当前接口不支持文字对话试用。");
   return new Request("POST",new InterfaceContracts.Wire("application/json",body));
  }
  if(chat&&protocol!=CapturePlans.Protocol.MODEL&&protocol!=CapturePlans.Protocol.OPENAI_RESPONSES)
   throw new ApiException(422,"INVALID_TRIAL_CHAT","请使用当前接口规格的试用表单");
  var guide=PublishedCallGuide.forInterface(entry);
  if(protocol.isHttp()){
   String method=guide.method()==null?"POST":guide.method();
   if(!Set.of("GET","POST").contains(method))
    throw new ApiException(422,"TRIAL_METHOD_UNAVAILABLE","此接口可正式调用，网页试用支持 GET 和 POST");
   byte[] request="GET".equals(method)?new byte[0]:PublishedCallGuide.applyTrialParameters(guide,body,false);
   return new Request(method,new InterfaceContracts.Wire("application/json",request));
  }
  String model=source==null?TrialModelRequest.publishedModel(entry):source.trialModel();
  InterfaceContracts.Wire wire;
  if(chat){
   byte[] framed=protocol==CapturePlans.Protocol.OPENAI_RESPONSES?InterfaceContracts.responsesChat(body,model).body():
       TrialModelRequest.body(body,model,true,permissions.thinkingField(entry,model));
   wire=new InterfaceContracts.Wire("application/json",PublishedCallGuide.applyTrialParameters(guide,framed,true));
  }else if(protocol.fixedContract()){
   wire=InterfaceContracts.wire(protocol,PublishedCallGuide.applyTrialParameters(guide,body,false),model,false);
  }else{
   byte[] framed=TrialModelRequest.body(body,model,false);
   wire=new InterfaceContracts.Wire("application/json",PublishedCallGuide.applyTrialParameters(guide,framed,false));
  }
  return new Request("POST",wire);
 }
 Dispatch admit(String actor,String permission,long bytes,boolean acknowledge){
  return admit(actor,permission,bytes,acknowledge,false,"");
 }
 Dispatch admit(String actor,String permission,long bytes,boolean acknowledge,boolean textModelTrial,String session){
  requireEnabled();return catalog.tx.execute(s->{
   catalog.actorLock(actor);catalog.db.queryForMap("SELECT id FROM trial_runtime_gate WHERE id=1 FOR UPDATE");
   catalog.db.update("DELETE FROM trial_execution_lease WHERE expires_at<=UTC_TIMESTAMP(3)");
   var p=permissions.get(actor,permission);if(!actor.equals(p.get("userId")))throw new ApiException(404,"NOT_FOUND","试用许可不存在");
   boolean formal=PublishedTrial.isPermit(p);
   String target=formal?(String)p.get("revisionId"):(String)p.get("trialGatewayRevisionId");
   if(target==null)throw new ApiException(409,"TRIAL_TARGET_STALE","请重新申请绑定目标的许可");
   Map<String,Object> context;
   if(formal){
    publishedCaptureSigner(); // Fail before consuming the permit if correlation cannot be signed.
    var entry=permissions.formalInterface(p);
    var identity=MarketTrialConsumer.formal(catalog,entry);
    if(identity==null)throw PublishedTrial.unavailable();
    var next=new LinkedHashMap<String,Object>();
    next.put("publishedRoute",true);next.put("trialPath",entry.path());next.put("gatewayKey",identity.key());
    next.put("sharedServiceKey",NativeServiceCredentials.shared(identity.consumer()));
    if(entry.protocol()==CapturePlans.Protocol.MODEL&&MarketNativeAiRoute.usesNativeModel(entry))next.put("nativeChatRoute",true);
    if(entry.protocol().realtime())next.put("realtimeModel",TrialModelRequest.publishedModel(entry));
    context=Map.copyOf(next);
   }else{
    var rows=catalog.db.queryForList("SELECT j.id,j.encrypted_context FROM trial_gateway_preparation x JOIN capability_job j ON j.id=x.operation_id WHERE x.revision_id=? AND j.state='SUCCEEDED' FOR SHARE",target);
    if(rows.isEmpty())throw new ApiException(409,"TRIAL_TARGET_UNAVAILABLE","试用目标尚未激活");
    var row=rows.getFirst();context=GatewayInventory.map(ConsoleRouteOptions.decodeObject(catalog.vault.decrypt((String)row.get("encrypted_context"),(String)row.get("id"))));
    if(!Boolean.TRUE.equals(context.get("trialActive")))throw new ApiException(409,"TRIAL_TARGET_UNAVAILABLE","试用目标只完成了配置准备");
   }
   var leases=catalog.db.queryForList("SELECT call_id,user_id FROM trial_execution_lease FOR UPDATE");
   if(leases.size()>=4||leases.stream().anyMatch(x->actor.equals(x.get("user_id"))))throw new ApiException(429,"TRIAL_CONCURRENCY_LIMIT","试用并发已达到上限");
   var a=permissions.consume(actor,permission,bytes,acknowledge,formal?null:target,textModelTrial);
   TrialCallBindings.recordAdmission(catalog,a,session);
   String serviceKey=Boolean.TRUE.equals(context.get("sharedServiceKey"))
       ?NativeServiceCredentials.name(catalog,context.get("gatewayKey").toString()):null;
   catalog.db.update("INSERT INTO trial_execution_lease(call_id,user_id,expires_at,service_key_consumer) VALUES(?,?,TIMESTAMPADD(SECOND,90,UTC_TIMESTAMP(3)),?)",a.callId(),actor,serviceKey);
   catalog.db.update("UPDATE trial_call_binding SET transport_state='DISPATCHED' WHERE call_id=?",a.callId());return new Dispatch(a,target,context);
  });
 }
 TrialGatewayTransport.Session open(Dispatch d,byte[] body,String session,TrialGatewayTransport.Sink sink){return open(d,body,session,Map.of(),sink);}
 TrialGatewayTransport.Session open(Dispatch d,byte[] body,String session,Map<String,String> protocolHeaders,TrialGatewayTransport.Sink sink){
  return open(d,"POST",body,session,protocolHeaders,sink);
 }
 TrialGatewayTransport.Session open(Dispatch d,String method,byte[] body,String session,Map<String,String> protocolHeaders,TrialGatewayTransport.Sink sink){
  return open(d,method,new InterfaceContracts.Wire("application/json",body),session,protocolHeaders,sink);
 }
 TrialGatewayTransport.Session open(Dispatch d,String method,InterfaceContracts.Wire wire,String session,Map<String,String> protocolHeaders,TrialGatewayTransport.Sink sink){
  String path=(String)d.context().getOrDefault("trialPath","/_platform_trial/"+d.targetId());
  boolean formal=Boolean.TRUE.equals(d.context().get("publishedRoute"));
  var headers=new HashMap<>(protocolHeaders);
  headers.putAll(gatewayHeaders(d,path,method,session));
  try{return transport.open(path,method,wire.contentType(),wire.body(),headers,new TrialGatewayTransport.Sink(){
   public void headers(int status,Map<String,String> response)throws java.io.IOException{
    var publicHeaders=new LinkedHashMap<String,String>();
    publicHeaders.put("Content-Type",response.get("Content-Type"));
    String mcpState=new McpTrialSessions(catalog).remember(d,status,protocolHeaders,response);
    if(mcpState!=null)publicHeaders.put(McpTrialSessions.STATE_HEADER,mcpState);
    sink.headers(status,Map.copyOf(publicHeaders));
   }
   public void write(byte[] bytes,int offset,int length)throws java.io.IOException{sink.write(bytes,offset,length);}
  },formal);}catch(RuntimeException e){complete(d,new TrialGatewayTransport.Outcome("TRANSPORT_FAILED",null,0));throw e;}
 }
 Map<String,String> gatewayHeaders(Dispatch d,String path,String method,String session){
  var headers=new LinkedHashMap<String,String>();
  var now=Instant.now();
  if(Boolean.TRUE.equals(d.context().get("publishedRoute"))){
   headers.putAll(publishedCaptureSigner().publishedHeaders(d.admission(),path,method,session,now));
   // Signed attribution is for the collector; the native route dispatch reads the HTTP header.
   if(Boolean.TRUE.equals(d.context().get("nativeChatRoute"))&&"POST".equals(method)
       &&d.admission().protocol()==CapturePlans.Protocol.MODEL&&MarketNativeAiRoute.supportsNativeModel(d.admission().protocol(),path)){
    String affinity=session.strip();
    // Preserve signed attribution for legacy values that cannot safely travel as an HTTP header.
    if(!affinity.isEmpty()&&affinity.chars().allMatch(c->c>=32&&c<=126))headers.put("X-Platform-Session-Id",affinity);
   }
  }else
   headers.putAll(new TrialGatewayContext((String)d.context().get("signingKey")).headers(d.admission(),path,method,session,now));
  headers.put("Authorization","Bearer "+d.context().get("gatewayKey"));
  return headers;
 }
 private TrialGatewayContext publishedCaptureSigner(){
  try{return new TrialGatewayContext(publishedCaptureKey);}
  catch(IllegalArgumentException e){throw new ApiException(503,"TRIAL_CAPTURE_UNAVAILABLE","试用调用记录的采集配置不可用");}
 }
 void complete(Dispatch d,TrialGatewayTransport.Outcome outcome){catalog.tx.executeWithoutResult(s->{catalog.db.update("UPDATE trial_call_binding SET transport_state=?,transport_http_status=? WHERE call_id=?",outcome.state(),outcome.httpStatus(),d.admission().callId());TrialCallBindings.recordOutcome(catalog.db,d.admission().callId(),outcome);catalog.db.update("DELETE FROM trial_execution_lease WHERE call_id=?",d.admission().callId());});}
}
