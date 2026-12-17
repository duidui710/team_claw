package com.ciic.platform;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
final class TrialInvocationController {
 final TrialInvocation invocation;final TrialPermissions permissions;
 TrialInvocationController(TrialInvocation invocation,TrialPermissions permissions){this.invocation=invocation;this.permissions=permissions;}
 @PostMapping("/api/v1/trial-permissions/{id}/invoke")
 void invoke(Authentication actor,@PathVariable String id,@RequestHeader(value="X-Platform-Session-Id",defaultValue="")String session,@RequestHeader(value="X-Trial-Effect-Acknowledged",defaultValue="false")boolean acknowledged,@RequestParam(defaultValue="false")boolean modelChat,@RequestParam(required=false)String mcpPreviousCallId,@RequestParam(required=false)String mcpProtocolVersion,@RequestParam(defaultValue="false")boolean mcpSubscription,@RequestParam(required=false)String mcpLastEventId,HttpServletRequest request,HttpServletResponse response)throws IOException{
  invocation.requireEnabled();if(request.getContentType()==null||!request.getContentType().split(";",2)[0].trim().equalsIgnoreCase("application/json"))throw new ApiException(415,"INVALID_TRIAL_REQUEST","试用正文须JSON");if(session.length()>128||session.chars().anyMatch(c->c<32||c==127))throw new ApiException(422,"INVALID_TRIAL_REQUEST","会话标识无效");
  var slot=invocation.acquireIntake();try{
  var permit=permissions.get(actor.getName(),id);if(!actor.getName().equals(permit.get("userId")))throw new ApiException(404,"NOT_FOUND","试用许可不存在");int max=((Number)permit.get("maxRequestBytes")).intValue();
  if(request.getContentLengthLong()>max)throw new ApiException(413,"TRIAL_REQUEST_TOO_LARGE","请求超过许可上限");
  byte[] body=request.getInputStream().readNBytes(max+1);if(body.length>max)throw new ApiException(413,"TRIAL_REQUEST_TOO_LARGE","请求超过许可上限");
  var sessions=new McpTrialSessions(invocation.catalog);
  Map<String,String> protocolHeaders;
  InterfaceContracts.Wire wire;
  String method;
  if(mcpSubscription){
   if(modelChat)throw new ApiException(422,"INVALID_TRIAL_CHAT","文字对话使用模型试用入口。");
   if(body.length!=0)throw new ApiException(422,"INVALID_TRIAL_REQUEST","MCP 订阅无请求正文");
   protocolHeaders=sessions.subscriptionHeaders(actor.getName(),permit,mcpPreviousCallId,mcpProtocolVersion,mcpLastEventId);
   wire=new InterfaceContracts.Wire("application/json",body);
   method="GET";
  }else{
   if(mcpLastEventId!=null)throw new ApiException(422,"INVALID_MCP_EVENT_ID","事件标识仅供订阅续接");
   var prepared=invocation.request(actor.getName(),permit,body,modelChat);
   wire=prepared.wire();
   method=prepared.method();
   if(wire.body().length>max)throw new ApiException(413,"TRIAL_REQUEST_TOO_LARGE","请求超过试用上限");
   protocolHeaders=sessions.headers(actor.getName(),permit,mcpPreviousCallId,mcpProtocolVersion);
  }
  var dispatch=invocation.admit(actor.getName(),id,Math.max(body.length,wire.body().length),acknowledged,modelChat,session);
  response.setHeader("Cache-Control","no-store");response.setHeader("X-Platform-Call-Id",dispatch.admission().callId());
  AsyncContext async;
  try{async=request.startAsync();async.setTimeout(65000);}catch(RuntimeException e){invocation.complete(dispatch,new TrialGatewayTransport.Outcome("DELIVERY_FAILED",null,0));throw e;}
  var active=new AtomicReference<TrialGatewayTransport.Session>();var disconnected=new AtomicBoolean();var began=new AtomicBoolean();
  async.addListener(new AsyncListener(){public void onComplete(AsyncEvent e){} public void onStartAsync(AsyncEvent e){} public void onTimeout(AsyncEvent e){cancel();}public void onError(AsyncEvent e){cancel();}private void cancel(){disconnected.set(true);var s=active.get();if(s!=null)s.close();}});
  try{
   var streaming=invocation.open(dispatch,method,wire,session,protocolHeaders,new TrialGatewayTransport.Sink(){
    public void headers(int status,Map<String,String> headers){
     response.setStatus(status);
     response.setContentType(headers.get("Content-Type"));
     String mcpState=headers.get(McpTrialSessions.STATE_HEADER);
     if(mcpState!=null)response.setHeader(McpTrialSessions.STATE_HEADER,mcpState);
     began.set(true);
    }
    public void write(byte[] data,int offset,int length)throws IOException{response.getOutputStream().write(data,offset,length);response.flushBuffer();}
   });
   active.set(streaming);if(disconnected.get())streaming.close();streaming.completion().whenComplete((outcome,error)->{
    try{invocation.complete(dispatch,outcome);if(!began.get()&&!disconnected.get()){response.setStatus("TIMED_OUT".equals(outcome.state())?504:502);response.setContentType("application/json");response.getOutputStream().write("{\"error\":{\"code\":\"TRIAL_TRANSPORT_FAILED\"}}".getBytes(java.nio.charset.StandardCharsets.UTF_8));}}
    catch(Exception ignored){}finally{slot.close();try{async.complete();}catch(IllegalStateException ignored){}}
   });
  }catch(RuntimeException e){async.complete();throw e;}
  }catch(IOException|RuntimeException e){slot.close();throw e;}
 }
}
