package com.ciic.platform;
import java.util.*;import org.junit.jupiter.api.*;import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;import static org.junit.jupiter.api.Assertions.*;
@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class McpTrialSessionsDatabaseTest {
 TrialGatewayPreparationDatabaseTest f;TrialPermissions permits;McpTrialSessions sessions;
 @BeforeEach void setup(){f=new TrialGatewayPreparationDatabaseTest();f.setup();f.db.update("UPDATE interface_trial_policy SET enabled=TRUE WHERE interface_id=?",f.iface);f.db.update("UPDATE trial_gateway_revision SET snapshot_json=JSON_SET(snapshot_json,'$.protocol','MCP_STREAMABLE_HTTP') WHERE id=?",f.target);permits=new TrialPermissions(f.catalog,f.db);permits.trialEnabled=true;sessions=new McpTrialSessions(f.catalog);}
 Map<String,Object> permit(String actor){return permits.issue(actor,f.cap,f.iface,KeyVault.id("idem"));}
 String bind(Map<String,Object> p){String call=KeyVault.id("call");f.db.update("INSERT INTO trial_call_binding(call_id,permission_id,user_id,capability_id,interface_id,revision_id,started_at) VALUES(?,?,?,?,?,?,UTC_TIMESTAMP(3))",call,p.get("permissionId"),p.get("userId"),f.cap,f.iface,f.revision);return call;}
 @Test void encryptedSessionSurvivesModuleRestartAndIsBoundToUserAndTarget(){var p=permit(f.reader);String call=bind(p);var admission=new TrialPermissions.Admission(call,java.time.Instant.now().toString(),p.get("permissionId").toString(),f.reader,f.cap,f.iface,f.revision,"/trial",CapturePlans.Protocol.MCP_STREAMABLE_HTTP,1048576);var dispatch=new TrialInvocation.Dispatch(admission,f.target,Map.of());assertEquals("bound",sessions.remember(dispatch,200,Map.of("Accept","application/json, text/event-stream"),Map.of("Mcp-Session-Id","synthetic-session-private")));String encrypted=f.db.queryForObject("SELECT encrypted_mcp_session FROM trial_call_binding WHERE call_id=?",String.class,call);assertFalse(encrypted.contains("synthetic-session-private"));var headers=new McpTrialSessions(f.catalog).headers(f.reader,permit(f.reader),call,"2025-06-18");assertEquals("synthetic-session-private",headers.get("Mcp-Session-Id"));assertEquals("application/json, text/event-stream",headers.get("Accept"));assertEquals("MCP_TRIAL_SESSION_NOT_FOUND",assertThrows(ApiException.class,()->sessions.headers(f.owner,permit(f.owner),call,"2025-06-18")).code);var other=new HashMap<>(p);other.put("interfaceId","different-interface");assertEquals("MCP_TRIAL_SESSION_NOT_FOUND",assertThrows(ApiException.class,()->sessions.headers(f.reader,other,call,"2025-06-18")).code);}
 @Test void missingSessionAndBadVersionRejectWithoutInventingState(){var p=permit(f.reader);String call=bind(p);assertEquals("MCP_TRIAL_SESSION_NOT_READY",assertThrows(ApiException.class,()->sessions.headers(f.reader,p,call,"2025-06-18")).code);assertEquals("MCP_PROTOCOL_VERSION_REQUIRED",assertThrows(ApiException.class,()->sessions.headers(f.reader,p,call,null)).code);assertEquals("INVALID_MCP_PROTOCOL_VERSION",assertThrows(ApiException.class,()->sessions.headers(f.reader,p,null,"2025-99-99")).code);assertFalse(McpTrialSessions.sid("with space"));assertFalse(McpTrialSessions.sid("x".repeat(129)));assertEquals(Map.of("Accept","application/json, text/event-stream"),sessions.headers(f.reader,p,null,null));}
 @Test void statelessSuccessKeepsTheNegotiatedVersionAndNeedsNoCallReference(){
  var p=permit(f.reader);
  String call=bind(p);
  var admission=new TrialPermissions.Admission(call,java.time.Instant.now().toString(),p.get("permissionId").toString(),f.reader,f.cap,f.iface,f.revision,"/trial",CapturePlans.Protocol.MCP_STREAMABLE_HTTP,1048576);
  var dispatch=new TrialInvocation.Dispatch(admission,f.target,Map.of());
  assertEquals("stateless",sessions.remember(dispatch,200,Map.of("Accept","application/json, text/event-stream"),Map.of()));
  assertNull(f.db.queryForObject("SELECT encrypted_mcp_session FROM trial_call_binding WHERE call_id=?",String.class,call));
  assertEquals(Map.of("Accept","application/json, text/event-stream","MCP-Protocol-Version","2025-06-18"),sessions.headers(f.reader,p,null,"2025-06-18"));
 }

 @Test void subscriptionResumesOnlyWithinAnOwnedMcpSession(){
  var permission=permit(f.reader);
  String call=bind(permission);
  f.db.update("UPDATE trial_call_binding SET encrypted_mcp_session=? WHERE call_id=?",sessions.catalog.vault.encrypt("session-1",call),call);
  var headers=sessions.subscriptionHeaders(f.reader,permission,call,"2025-06-18","event-1");
  assertEquals("text/event-stream",headers.get("Accept"));
  assertEquals("session-1",headers.get("Mcp-Session-Id"));
  assertEquals("event-1",headers.get("Last-Event-ID"));
  assertEquals("MCP_TRIAL_SESSION_REQUIRED",assertThrows(ApiException.class,
    ()->sessions.subscriptionHeaders(f.reader,permission,null,"2025-06-18","event-1")).code);
  assertEquals("INVALID_MCP_EVENT_ID",assertThrows(ApiException.class,
    ()->sessions.subscriptionHeaders(f.reader,permission,call,"2025-06-18","illegal\r\nvalue")).code);
 }

}
