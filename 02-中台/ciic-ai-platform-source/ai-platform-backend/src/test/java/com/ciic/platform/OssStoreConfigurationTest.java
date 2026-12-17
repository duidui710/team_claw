package com.ciic.platform;
import com.ciic.platform.storage.ObjectTransport;
import com.ciic.platform.storage.EncryptedContentObjects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.SpringApplication;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="RUN_CONTENT_STORAGE_DB_TEST",matches="true")
class OssStoreConfigurationTest {
 @Test void realSpringWiringIngestsAndReadsAcrossArchiveSwitch(){
  var transport=new OssStoreDatabaseTest.Memory();
  Map<String,Object> props=new HashMap<>();
  props.put("spring.datasource.url",System.getenv("CONTENT_TEST_DB_URL"));
  props.put("spring.datasource.username",System.getenv("CONTENT_TEST_USER"));props.put("spring.datasource.password",System.getenv("CONTENT_TEST_PASSWORD"));
  props.put("server.port",0);props.put("platform.content-storage.backend","aliyun-oss");props.put("platform.content-storage.prefix","test-content/");
  props.put("platform.content-storage.upload-interval-ms",86400000);props.put("platform.body-retention-interval-ms",86400000);
  props.put("platform.vault-key","11".repeat(32));props.put("platform.fingerprint-key","22".repeat(32));
  props.put("platform.admin-password","verification-only-password");props.put("platform.collector-token","verification-only-collector-token");
  props.put("spring.main.banner-mode","off");
  var app=new SpringApplication(PlatformApplication.class);
  app.addInitializers(c->{c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("verification",props));((GenericApplicationContext)c).registerBean(ObjectTransport.class,()->transport);});
  try(var context=app.run()){
   assertTrue(context.getBean(CallContentStore.class) instanceof OssCallContentStore);
   assertTrue(context.getBeansOfType(SqlCallContentStore.class).isEmpty());
   var service=context.getBean(CallRecordService.class);var contents=context.getBean(CallContents.class);var store=context.getBean(OssCallContentStore.class);var db=context.getBean(JdbcTemplate.class);
   String call="spring-"+UUID.randomUUID();var mapper=JsonMapper.builder().build();
   Map<String,Object> event=new HashMap<>();event.put("callId",call);event.put("eventId",call+"-start");event.put("type","START");event.put("source","FORMAL");event.put("startedAt",java.time.Instant.now().toString());
   service.ingest(mapper.convertValue(event,CallController.Event.class));
   byte[] bytes="safe sample".getBytes(java.nio.charset.StandardCharsets.UTF_8);String digest=EncryptedContentObjects.sha256(bytes);
   event.put("eventId",call+"-part");event.put("type","BODY_PART");event.put("schemaVersion",2);
   event.put("part",new CallContents.Part("body","BODY","RESPONSE_CLIENT","application/json",0,Base64.getEncoder().encodeToString(bytes),digest,true));
   service.ingest(mapper.convertValue(event,CallController.Event.class));
   event.remove("part");event.put("eventId",call+"-final");event.put("type","FINAL");event.put("status","DENIED");event.put("httpStatus",401);event.put("captureState","COMPLETE");
   event.put("partManifest",List.of(new CallContents.Manifest("body","BODY","RESPONSE_CLIENT","application/json",1,(long)bytes.length,digest)));
   service.ingest(mapper.convertValue(event,CallController.Event.class));
   String admin=db.queryForObject("SELECT id FROM platform_user WHERE role='PLATFORM_ADMIN' LIMIT 1",String.class);
   assertEquals(Base64.getEncoder().encodeToString(bytes),contents.chunk(admin,call,"body",0).get("dataBase64"));
   assertEquals(1,store.uploadPending(8));
   assertEquals(Base64.getEncoder().encodeToString(bytes),contents.chunk(admin,call,"body",0).get("dataBase64"));
   assertEquals("COMPLETE",service.detail(admin,call).get("captureState"));
   var applications=context.getBean(ApplicationService.class);
   String appId=(String)applications.create(admin,"identity-fixture").get("applicationId");String other=(String)applications.create(admin,"identity-other").get("applicationId");
   String linked="linked-"+UUID.randomUUID();Map<String,Object> identity=new HashMap<>();identity.put("callId",linked);identity.put("eventId",linked+"-start");identity.put("type","START");identity.put("source","FORMAL");identity.put("startedAt",java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS).toString());identity.put("sessionId","native-session");identity.put("schemaVersion",3);
   service.ingest(mapper.convertValue(identity,CallController.Event.class));
   identity.put("type","IDENTITY");identity.put("applicationId",appId);identity.put("eventId",linked+"-identity");service.ingest(mapper.convertValue(identity,CallController.Event.class));
   assertEquals(appId,db.queryForObject("SELECT app_id FROM call_record WHERE call_id=?",String.class,linked));
   assertTrue((Boolean)service.ingest(mapper.convertValue(identity,CallController.Event.class)).get("duplicate"));
   identity.put("applicationId",other);identity.put("eventId",linked+"-reassign");assertThrows(ApiException.class,()->service.ingest(mapper.convertValue(identity,CallController.Event.class)));
   identity.put("applicationId",appId);identity.put("eventId",linked+"-changed-session");identity.put("sessionId","forged-session");assertThrows(ApiException.class,()->service.ingest(mapper.convertValue(identity,CallController.Event.class)));
   identity.put("sessionId","native-session");identity.put("eventId",linked+"-final");identity.put("type","FINAL");identity.put("status","SUCCEEDED");identity.put("httpStatus",200);identity.put("captureState","MISSING");service.ingest(mapper.convertValue(identity,CallController.Event.class));
   identity.put("eventId",linked+"-late-identity");identity.put("type","IDENTITY");assertThrows(ApiException.class,()->service.ingest(mapper.convertValue(identity,CallController.Event.class)));

  }
 }
}
