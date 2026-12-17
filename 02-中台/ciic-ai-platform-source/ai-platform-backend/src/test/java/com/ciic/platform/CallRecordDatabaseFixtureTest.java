package com.ciic.platform;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CallRecordDatabaseFixtureTest {
 @Test void permitsDedicatedLoopbackFixtureWithDynamicPort(){
  assertTrue(CallRecordDatabaseFixture.isDisposableUrl("jdbc:mysql://127.0.0.1:53218/ai_platform_plan_review_452ad324?serverTimezone=UTC&connectTimeout=3000&socketTimeout=10000"));
  assertTrue(CallRecordDatabaseFixture.isDisposableUrl("jdbc:mysql://127.0.0.1:13307/ai_platform_plan_review_452ad324?serverTimezone=UTC"));
 }

 @Test void rejectsSharedSchemaRemoteHostMalformedPortAndUnapprovedOptions(){
  for(String url:new String[]{null,
    "jdbc:mysql://127.0.0.1:53218/ai_platform?serverTimezone=UTC",
    "jdbc:mysql://192.0.2.4:53218/ai_platform_plan_review_452ad324?serverTimezone=UTC",
    "jdbc:mysql://127.0.0.1:65536/ai_platform_plan_review_452ad324?serverTimezone=UTC",
    "jdbc:mysql://127.0.0.1:53218/ai_platform_plan_review_452ad324?serverTimezone=UTC&allowMultiQueries=true"}){
   assertFalse(CallRecordDatabaseFixture.isDisposableUrl(url),url);
  }
 }
}
