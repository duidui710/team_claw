package com.ciic.platform;

import com.ciic.platform.storage.*;
import com.aliyun.oss.common.auth.DefaultCredentialProvider;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.flywaydb.core.Flyway;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real SDK + disposable MySQL + independently restartable disk-backed HTTP fixture. */
@EnabledIfEnvironmentVariable(named="RUN_CONTENT_STORAGE_DB_TEST",matches="true")
class LocalOssDatabaseTest {
 @TempDir Path directory;
 LocalOssFixture server;AliyunOssTransport transport;OssCallContentStore store;
 JdbcTemplate db;TransactionTemplate tx;
 final KeyVault vault=new KeyVault("11".repeat(32),"22".repeat(32));
 String call="disk-"+UUID.randomUUID();
 @BeforeEach void setup() throws Exception {
  var source=new DriverManagerDataSource(System.getenv("CONTENT_TEST_DB_URL"),System.getenv("CONTENT_TEST_USER"),System.getenv("CONTENT_TEST_PASSWORD"));
  Flyway.configure().dataSource(source).locations("classpath:db/migration").load().migrate();
  db=new JdbcTemplate(source);tx=new TransactionTemplate(new DataSourceTransactionManager(source));tx.setTimeout(15);
  server=new LocalOssFixture(directory);server.start(0);reconnect();
  db.update("INSERT INTO call_content(call_id,content_id,kind,location,media_type,expires_at) VALUES(?,'body','BODY','RESPONSE_CLIENT','application/json',TIMESTAMPADD(DAY,90,CURRENT_TIMESTAMP(6)))",call);
 }
 void reconnect(){transport=new AliyunOssTransport(server.endpoint(),"fixture-bucket","test-content/",new DefaultCredentialProvider(LocalOssFixture.ACCESS,LocalOssFixture.SECRET),true);store=new OssCallContentStore(db,vault,transport,tx,"test-content/",64*1024*1024);}
 @AfterEach void close(){if(transport!=null)transport.close();if(server!=null)server.close();db.update("DELETE FROM call_content_chunk WHERE call_id=?",call);db.update("DELETE FROM call_content WHERE call_id=?",call);db.update("UPDATE content_storage_budget SET pending_bytes=0 WHERE id=1");}
 void put(int sequence,byte[] bytes){tx.executeWithoutResult(s->store.put(call,"body",sequence,bytes,EncryptedContentObjects.sha256(bytes)));}
 void retry(){db.update("UPDATE call_content_chunk SET next_upload_at=CURRENT_TIMESTAMP(6) WHERE call_id=?",call);}
 @Test void fullBase64OriginalSurvivesServerAndClientRestart() throws Exception {
  byte[] file=new byte[800000];new Random(13).nextBytes(file);
  byte[] original=("{\"file\":\""+Base64.getEncoder().encodeToString(file)+"\",\"fileType\":0}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
  var parts=new ArrayList<byte[]>();for(int offset=0;offset<original.length;offset+=65536)parts.add(Arrays.copyOfRange(original,offset,Math.min(original.length,offset+65536)));
  for(int i=0;i<parts.size();i++)put(i,parts.get(i));
  assertEquals(parts.size(),store.uploadPending(64));assertEquals(parts.size(),server.objectCount());
  assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM call_content_chunk WHERE call_id=? AND encrypted_value IS NOT NULL",Integer.class,call));
  // All originals are now read via the SDK from persistent encrypted object files.
  int port=server.endpoint().getPort();transport.close();server.close();server=new LocalOssFixture(directory);server.start(port);reconnect();
  var recovered=new java.io.ByteArrayOutputStream();for(int i=0;i<parts.size();i++)recovered.write(store.get(call,"body",i));
  assertArrayEquals(original,recovered.toByteArray());
  try(var files=Files.list(directory)){for(Path p:files.toList()){assertEquals("rw-------",java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(p)));assertFalse(new String(Files.readAllBytes(p),java.nio.charset.StandardCharsets.UTF_8).contains("\"fileType\""));}}
 }
 @Test void unavailableUploadRetainsSqlAndRecoversWithoutGatewayChange() throws Exception {
  byte[] original="complete-original-with-base64".getBytes(java.nio.charset.StandardCharsets.UTF_8);put(0,original);server.failWrites=true;
  assertEquals(0,store.uploadPending(8));assertEquals(0,server.objectCount());assertArrayEquals(original,store.get(call,"body",0));
  transport.close();server.failWrites=false;reconnect();retry();assertEquals(1,store.uploadPending(8));assertArrayEquals(original,store.get(call,"body",0));assertEquals(1,server.objectCount());
 }
 @Test void failedDeleteRetainsReferenceThenDeletesAfterRestart() throws Exception {
  put(0,new byte[]{1,2,3});assertEquals(1,store.uploadPending(8));
  db.update("UPDATE call_content SET expires_at=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)) WHERE call_id=?",call);server.failDeletes=true;
  assertEquals(0,store.purgeExpired(8));assertEquals(1,server.objectCount());assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM call_content_chunk WHERE call_id=?",Integer.class,call));
  int port=server.endpoint().getPort();transport.close();server.close();server=new LocalOssFixture(directory);server.start(port);reconnect();retry();
  assertEquals(1,store.purgeExpired(8));assertEquals(0,server.objectCount());
 }
 @Test void wrongSignatureCannotReadWriteOrDelete() throws Exception {
  String key="test-content/"+"a".repeat(64);transport.put(key,new byte[]{4,5});
  try(var bad=new AliyunOssTransport(server.endpoint(),"fixture-bucket","test-content/",new DefaultCredentialProvider(LocalOssFixture.ACCESS,"incorrect"),true)){
   assertThrows(IllegalStateException.class,()->bad.put(key,new byte[]{9}));assertThrows(IllegalStateException.class,()->bad.get(key,10));assertThrows(IllegalStateException.class,()->bad.delete(key));
  }
  assertArrayEquals(new byte[]{4,5},transport.get(key,10));assertEquals(1,server.objectCount());
 }
}
