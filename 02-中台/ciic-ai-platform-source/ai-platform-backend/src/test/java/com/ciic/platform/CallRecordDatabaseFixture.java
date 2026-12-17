package com.ciic.platform;

import java.util.regex.Pattern;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Migrates only an explicitly selected loopback test schema using its scoped account. */
final class CallRecordDatabaseFixture {
 private static final Pattern URL=Pattern.compile(
   "jdbc:mysql://127\\.0\\.0\\.1:([1-9][0-9]{0,4})/ai_platform_plan_review_[a-f0-9]+"
   +"\\?serverTimezone=UTC(?:&connectTimeout=3000&socketTimeout=10000)?");

 private CallRecordDatabaseFixture() {}

 static DriverManagerDataSource create(){
  String url=System.getenv("CAPTURE_TEST_DB_URL");
  if(!isDisposableUrl(url))throw new IllegalArgumentException("Disposable SQL required");
  var ds=new DriverManagerDataSource(url,System.getenv("CAPTURE_TEST_USER"),System.getenv("CAPTURE_TEST_PASSWORD"));
  Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
  return ds;
 }

 static boolean isDisposableUrl(String url){
  if(url==null)return false;
  var match=URL.matcher(url);
  return match.matches()&&Integer.parseInt(match.group(1))<=65535;
 }
}
