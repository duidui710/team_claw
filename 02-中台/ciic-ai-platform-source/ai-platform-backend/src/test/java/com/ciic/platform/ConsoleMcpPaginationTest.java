package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ConsoleMcpPaginationTest {
 @Test void combinedPagesHaveAccurateTotalsAndNoRepeatedManagedRows(){
  var nativeRows=new ArrayList<Map<String,Object>>();for(int i=0;i<127;i++)nativeRows.add(Map.of("name","native-"+i));
  var managed=List.<Map<String,Object>>of(Map.of("name","managed-a"),Map.of("name","managed-b"));
  var first=ConsoleMcpRoutes.mergePage(Map.of("success",true),nativeRows,managed,Map.of("pageNum","1","pageSize","100"));
  var second=ConsoleMcpRoutes.mergePage(Map.of("success",true),nativeRows,managed,Map.of("pageNum","2","pageSize","100"));
  assertEquals(129,first.get("total"));assertEquals(129,second.get("total"));
  var a=(List<?>)first.get("data");var b=(List<?>)second.get("data");assertEquals(100,a.size());assertEquals(29,b.size());
  var names=new HashSet<>();for(var row:a)assertTrue(names.add(GatewayInventory.map(row).get("name")));for(var row:b)assertTrue(names.add(GatewayInventory.map(row).get("name")));assertEquals(129,names.size());assertTrue(names.contains("managed-b"));
 }
 @Test void unpagedNativeConsoleReceivesAllRowsAndRejectsNameCollisions(){
  var nativeRows=List.<Map<String,Object>>of(Map.of("name","original"));var managed=List.<Map<String,Object>>of(Map.of("name","managed"));
  assertEquals(2,((List<?>)ConsoleMcpRoutes.mergePage(Map.of("success",true),nativeRows,managed,Map.of("type","DIRECT_ROUTE")).get("data")).size());
  assertThrows(ApiException.class,()->ConsoleMcpRoutes.mergePage(Map.of(),nativeRows,List.of(Map.of("name","original")),Map.of()));
 }
 @Test void managedItemsHonorNativeFiltersAndRejectInvalidPages(){
  assertTrue(ConsoleMcpRoutes.managedMatches("managed-one",Map.of("mcpServerName","one","type","DIRECT_ROUTE")));
  assertFalse(ConsoleMcpRoutes.managedMatches("managed-one",Map.of("mcpServerName","other")));
  assertFalse(ConsoleMcpRoutes.managedMatches("managed-one",Map.of("type","DB")));
  assertFalse(ConsoleMcpRoutes.managedMatches("managed-one",Map.of("unsupportedFilter","x")));
  assertThrows(ApiException.class,()->ConsoleMcpRoutes.mergePage(Map.of(),List.of(),List.of(),Map.of("pageSize","0")));
 }
 @Test void nativePageRetainsEncodedFiltersWithoutForwardingCallerPage(){
  assertEquals("/v1/mcpServer?mcpServerName=a%26b&type=DIRECT_ROUTE&pageNum=2&pageSize=100",ConsoleMcpRoutes.nativePagePath(Map.of("mcpServerName","a&b","type","DIRECT_ROUTE","pageNum","9","pageSize","10"),2));
 }
}
