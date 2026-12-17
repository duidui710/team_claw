package com.ciic.platform;
import java.util.*;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class FourViewOriginalDatabaseTest {
 CallController.Event event(CallUsageDatabaseTest f,String type,CallContents.Part part,List<CallContents.Manifest> manifest){
  return new CallController.Event(KeyVault.id("event"),f.call,type,f.app,null,"model-fixture","FORMAL",null,"session",null,"2026-10-10T00:00:00Z","FINAL".equals(type)?"SUCCEEDED":null,"FINAL".equals(type)?200:null,null,Map.of("configurationRevisionId","config-v1","revisionId","route-v1"),null,"FINAL".equals(type)?"COMPLETE":null,4,part,manifest,"FULL_ORIGINAL");
 }
 @Test void fourLargeBase64OriginalsUseStablePrivateApisWithoutOverwrite(){
  var f=new CallUsageDatabaseTest();f.setup();var contents=new CallContents(f.db,new SqlCallContentStore(f.db,new KeyVault("a".repeat(64),"b".repeat(64))));
  var originals=new LinkedHashMap<String,byte[]>();var locations=Map.of("request","REQUEST_CLIENT","request-upstream","REQUEST_UPSTREAM","response-upstream","RESPONSE_UPSTREAM","response","RESPONSE_CLIENT");var manifests=new ArrayList<CallContents.Manifest>();
  for(String id:List.of("request","request-upstream","response-upstream","response")){
   byte[] raw=("{\"view\":\""+id+"\",\"file\":\""+"YWJj".repeat(40960)+"\"}").getBytes(StandardCharsets.UTF_8);originals.put(id,raw);int count=0;
   for(int offset=0;offset<raw.length;offset+=65536){byte[] chunk=Arrays.copyOfRange(raw,offset,Math.min(raw.length,offset+65536));var part=new CallContents.Part(id,"BODY",locations.get(id),"application/json",count++,Base64.getEncoder().encodeToString(chunk),CallContents.sha(chunk),false);var event=event(f,"BODY_PART",part,null);f.ingest(event);assertEquals(true,f.ingest(event).get("duplicate"));}
   manifests.add(new CallContents.Manifest(id,"BODY",locations.get(id),"application/json",count,(long)raw.length,CallContents.sha(raw)));
  }
  var terminal=event(f,"FINAL",null,manifests);f.ingest(terminal);assertEquals(true,f.ingest(terminal).get("duplicate"));assertEquals("COMPLETE",f.service.detail(f.owner,f.call).get("captureState"));
  for(String user:List.of(f.owner,f.collab,f.admin)){
   assertEquals(4,((List<?>)((Map<?,?>)f.service.body(user,f.call)).get("parts")).size());
   for(var m:manifests){assertEquals(m.location(),contents.describe(user,f.call,m.contentId()).get("location"));var body=new ByteArrayOutputStream();for(int n=0;n<m.chunkCount();n++)body.writeBytes(Base64.getDecoder().decode(contents.chunk(user,f.call,m.contentId(),n).get("dataBase64").toString()));assertArrayEquals(originals.get(m.contentId()),body.toByteArray());}
  }
  for(String id:originals.keySet()){assertEquals(404,assertThrows(ApiException.class,()->contents.chunk(f.stranger,f.call,id,0)).status);assertFalse(f.db.queryForObject("SELECT encrypted_value FROM call_content_chunk WHERE call_id=? AND content_id=? AND sequence_no=0",String.class,f.call,id).contains("YWJjYWJjYWJjYWJj"));}
  f.db.update("DELETE FROM application_member WHERE app_id=? AND user_id=?",f.app,f.collab);assertEquals(404,assertThrows(ApiException.class,()->contents.describe(f.collab,f.call,"response-upstream")).status);assertEquals("COMPLETE",contents.describe(f.admin,f.call,"response-upstream").get("state"));
 }
 @Test void sameContentIdCannotChangeViewAndExpiredOriginalCannotBeRead(){
  var f=new CallUsageDatabaseTest();f.setup();byte[] raw="{\"view\":\"upstream\"}".getBytes(StandardCharsets.UTF_8);String sha=CallContents.sha(raw);var part=new CallContents.Part("response-upstream","BODY","RESPONSE_UPSTREAM","application/json",0,Base64.getEncoder().encodeToString(raw),sha,false);f.ingest(event(f,"BODY_PART",part,null));
  var forged=new CallContents.Part("response-upstream","BODY","RESPONSE_CLIENT","application/json",0,part.dataBase64(),sha,false);assertEquals("CONTENT_CONFLICT",assertThrows(ApiException.class,()->f.ingest(event(f,"BODY_PART",forged,null))).code);
  f.ingest(event(f,"FINAL",null,List.of(new CallContents.Manifest(part.contentId(),"BODY",part.location(),part.mediaType(),1,(long)raw.length,sha))));
  f.db.update("UPDATE call_content SET expires_at=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)) WHERE call_id=?",f.call);var contents=new CallContents(f.db,new SqlCallContentStore(f.db,new KeyVault("a".repeat(64),"b".repeat(64))));assertEquals(410,assertThrows(ApiException.class,()->contents.chunk(f.owner,f.call,part.contentId(),0)).status);
 }
}
