package com.ciic.platform;

import com.ciic.platform.storage.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import javax.sql.DataSource;
import java.sql.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

/** Explicit opt-in: real MySQL, throwaway database, in-memory ciphertext transport. */
@EnabledIfEnvironmentVariable(named="RUN_CONTENT_STORAGE_DB_TEST",matches="true")
class OssStoreDatabaseTest {
 static String schema;
 static JdbcTemplate admin,db;
 static DataSource source;
 static AtomicBoolean failCommitUpdate=new AtomicBoolean();
 TransactionTemplate tx;
 OssCallContentStore store;
 Memory transport;
 String call;
 final KeyVault vault=new KeyVault("11".repeat(32),"22".repeat(32));
 static final String content="body";
 static class Memory implements ObjectTransport {
  final Map<String,byte[]> objects=new ConcurrentHashMap<>();final AtomicInteger puts=new AtomicInteger();
  volatile boolean failBeforePut,failAfterPut,failDelete;
  public void put(String key,byte[] bytes){puts.incrementAndGet();if(failBeforePut)throw new IllegalStateException("fixture");objects.put(key,bytes.clone());if(failAfterPut)throw new IllegalStateException("fixture lost upload response");}
  public byte[] get(String key,int maximum){byte[] b=objects.get(key);if(b==null)throw new IllegalStateException("fixture missing");if(b.length>maximum)throw new IllegalStateException("fixture bound");return b.clone();}
  public void delete(String key){if(failDelete)throw new IllegalStateException("fixture delete unavailable");objects.remove(key);}
  public void close(){}
 }
 @BeforeAll static void createDatabase() {
  String password=System.getenv("CONTENT_TEST_PASSWORD");assertNotNull(password);
  String url=System.getenv("CONTENT_TEST_DB_URL");String user=System.getenv("CONTENT_TEST_USER");
  var original=new DriverManagerDataSource(url,user,password);
  Flyway.configure().dataSource(original).locations("classpath:db/migration").load().migrate();
  source=new DelegatingDataSource(original){
   @Override public Connection getConnection() throws SQLException {return wrap(super.getConnection());}
   Connection wrap(Connection connection){return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class[]{Connection.class},(p,m,args)->{
    try{
     Object result=m.invoke(connection,args);
     if(m.getName().equals("prepareStatement") && args[0].toString().contains("SET encrypted_value=NULL,upload_state='UPLOADED'")){
      PreparedStatement statement=(PreparedStatement)result;
      return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),new Class[]{PreparedStatement.class},(sp,sm,sa)->{
       if(sm.getName().equals("executeUpdate")&&failCommitUpdate.compareAndSet(true,false))throw new SQLTransientConnectionException("fixture database failure after object upload");
       try{return sm.invoke(statement,sa);}catch(InvocationTargetException e){throw e.getCause();}
      });
     }
     return result;
    }catch(InvocationTargetException e){throw e.getCause();}
   });}
  };db=new JdbcTemplate(source);
 }
 @BeforeEach void setup(){
  call="call-"+UUID.randomUUID().toString();transport=new Memory();tx=new TransactionTemplate(new DataSourceTransactionManager(source));tx.setTimeout(15);
  store=new OssCallContentStore(db,vault,transport,tx,"test-content/",65536);
  db.update("INSERT INTO call_content(call_id,content_id,kind,location,media_type,expires_at) VALUES(?,?,'BODY','RESPONSE_CLIENT','application/json',TIMESTAMPADD(DAY,90,CURRENT_TIMESTAMP(6)))",call,content);
 }
 @AfterEach void cleanup(){failCommitUpdate.set(false);db.update("UPDATE content_storage_budget SET pending_bytes=0 WHERE id=1");db.update("DELETE FROM call_content_chunk WHERE call_id=?",call);db.update("DELETE FROM call_content WHERE call_id=?",call);}
 byte[] bytes(){return "private fixture content".getBytes(java.nio.charset.StandardCharsets.UTF_8);}
 void put(int sequence,byte[] bytes){tx.executeWithoutResult(s->store.put(call,content,sequence,bytes,EncryptedContentObjects.sha256(bytes)));}
 Map<String,Object> row(){return db.queryForMap("SELECT * FROM call_content_chunk WHERE call_id=? AND content_id=? AND sequence_no=0",call,content);}
 void retryNow(){db.update("UPDATE call_content_chunk SET next_upload_at=CURRENT_TIMESTAMP(6) WHERE call_id=?",call);}
 void expire(){db.update("UPDATE call_content SET expires_at=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(6)) WHERE call_id=?",call);}
 @Test void committedIntentReadsBeforeAndAfterUpload(){
  put(0,bytes());assertTrue(transport.objects.isEmpty());assertEquals("PENDING",row().get("upload_state"));assertArrayEquals(bytes(),store.get(call,content,0));
  assertEquals(1,store.uploadPending(8));assertNull(row().get("encrypted_value"));assertEquals("UPLOADED",row().get("upload_state"));assertArrayEquals(bytes(),store.get(call,content,0));
 }
 @Test void rolledBackEventNeverCreatesObjectOrIntent(){
  assertThrows(IllegalStateException.class,()->tx.executeWithoutResult(s->{store.put(call,content,0,bytes(),EncryptedContentObjects.sha256(bytes()));throw new IllegalStateException("fixture event rollback");}));
  assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM call_content_chunk WHERE call_id=?",Integer.class,call));assertEquals(0,store.uploadPending(8));assertTrue(transport.objects.isEmpty());
 }
 @Test void lostUploadResponseRetainsTrackedObjectAndRetriesSameKey(){
  put(0,bytes());transport.failAfterPut=true;assertEquals(0,store.uploadPending(8));assertEquals(1,transport.objects.size());assertNotNull(row().get("encrypted_value"));assertArrayEquals(bytes(),store.get(call,content,0));
  transport.failAfterPut=false;retryNow();assertEquals(1,store.uploadPending(8));assertEquals(1,transport.objects.size());assertEquals(2,transport.puts.get());
 }
 @Test void databaseFailureAfterObjectWriteKeepsDurableIntent(){
  put(0,bytes());failCommitUpdate.set(true);assertEquals(0,store.uploadPending(8));assertEquals(1,transport.objects.size());assertEquals("PENDING",row().get("upload_state"));assertNotNull(row().get("encrypted_value"));
  assertEquals(1,store.uploadPending(8));assertNull(row().get("encrypted_value"));assertEquals(1,transport.objects.size());
 }
 @Test void deleteFailureKeepsReferenceAndLaterSucceeds(){
  put(0,bytes());store.uploadPending(8);expire();transport.failDelete=true;assertEquals(0,store.purgeExpired(8));assertEquals("UPLOADED",row().get("upload_state"));assertEquals(1,transport.objects.size());
  transport.failDelete=false;retryNow();assertEquals(1,store.purgeExpired(8));assertTrue(transport.objects.isEmpty());assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM call_content_chunk WHERE call_id=?",Integer.class,call));
 }
 @Test void expiredPendingIntentAlsoCleansAlreadyUploadedObject(){
  put(0,bytes());transport.failAfterPut=true;store.uploadPending(8);expire();retryNow();assertEquals(0,store.uploadPending(8));assertEquals(1,store.purgeExpired(8));assertTrue(transport.objects.isEmpty());
 }
 @Test void boundedStagingRejectsOverflowAndFreesAfterUpload(){
  byte[] maximum=new byte[65536];put(0,maximum);
  var error=assertThrows(ApiException.class,()->put(1,new byte[]{1}));assertEquals("CONTENT_STAGING_FULL",error.code);
  assertEquals(1,store.uploadPending(8));put(1,new byte[]{1});assertArrayEquals(new byte[]{1},store.get(call,content,1));
 }
 @Test void concurrentStagingCannotExceedDurableBudget() throws Exception {
  var pool=Executors.newFixedThreadPool(2);byte[] maximum=new byte[65536];
  java.util.function.IntFunction<Boolean> attempt=sequence->{try{put(sequence,maximum);return true;}catch(ApiException e){assertEquals("CONTENT_STAGING_FULL",e.code);return false;}};
  try{var a=pool.submit(()->attempt.apply(0));var b=pool.submit(()->attempt.apply(1));assertNotEquals(a.get(20,TimeUnit.SECONDS),b.get(20,TimeUnit.SECONDS));assertEquals(65536L,db.queryForObject("SELECT pending_bytes FROM content_storage_budget WHERE id=1",Long.class));}
  finally{pool.shutdownNow();}
  assertEquals(1,store.uploadPending(8));assertEquals(0L,db.queryForObject("SELECT pending_bytes FROM content_storage_budget WHERE id=1",Long.class));
 }
 @Test void reconstructionRecoversPendingTasksAndReadsHistoricalSql(){
  new SqlCallContentStore(db,vault).put(call,content,1,bytes(),EncryptedContentObjects.sha256(bytes()));
  put(0,bytes());store=new OssCallContentStore(db,vault,transport,tx,"test-content/",65536);
  assertArrayEquals(bytes(),store.get(call,content,1));assertEquals(1,store.uploadPending(8));assertArrayEquals(bytes(),store.get(call,content,0));
  assertThrows(ApiException.class,()->new SqlCallContentStore(db,vault).get(call,content,0));
 }
 @Test void concurrentWorkersUploadEachIntentOnce() throws Exception {
  put(0,bytes());var pool=Executors.newFixedThreadPool(2);
  try{var a=pool.submit(()->store.uploadPending(8));var b=pool.submit(()->store.uploadPending(8));assertEquals(1,a.get(20,TimeUnit.SECONDS)+b.get(20,TimeUnit.SECONDS));assertEquals(1,transport.puts.get());}finally{pool.shutdownNow();}
 }
 @Test void missingOrTamperedObjectIsNotReturnedAsValidContent(){
  put(0,bytes());store.uploadPending(8);String key=(String)row().get("object_key");transport.objects.put(key,new byte[]{1});assertThrows(IllegalStateException.class,()->store.get(call,content,0));
  transport.objects.remove(key);assertThrows(IllegalStateException.class,()->store.get(call,content,0));
 }
}
