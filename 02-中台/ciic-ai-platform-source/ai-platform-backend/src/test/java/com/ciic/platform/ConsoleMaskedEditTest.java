package com.ciic.platform;
import java.util.*;import org.junit.jupiter.api.Test;import static org.junit.jupiter.api.Assertions.*;
class ConsoleMaskedEditTest {
 @Test void hiddenCredentialSurvivesAdjacentEdit(){var original=Map.<String,Object>of("name","r","headerControl",Map.of("request",Map.of("set",List.of(Map.of("key","Authorization","value","Bearer fixture"),Map.of("key","x-label","value","before")))));var safe=GatewayInventory.map(GatewaySafeView.value("configuration",original));var request=GatewayInventory.map(GatewayInventory.map(safe.get("headerControl")).get("request"));var list=new ArrayList<Object>((List<?>)request.get("set"));list.set(1,Map.of("key","x-label","value","after"));request.put("set",list);String merged=CapabilityModels.encode(ConsoleMaskedEdit.merge(original,safe));assertTrue(merged.contains("Bearer fixture"));assertTrue(merged.contains("after"));assertFalse(merged.contains(GatewaySafeView.HIDDEN));}
 @Test void movingCredentialOrInventingPlaceholderIsRejected(){var old=List.of(Map.of("name","a","password","fixture"),Map.of("name","b","password","other"));var visible=new ArrayList<>((List<?>)GatewaySafeView.value("configuration",old));Collections.reverse(visible);assertThrows(ApiException.class,()->ConsoleMaskedEdit.merge(old,visible));assertThrows(ApiException.class,()->ConsoleMaskedEdit.merge(Map.of(),Map.of("password",GatewaySafeView.HIDDEN)));}
 @Test void headerNamesStayVisibleButSensitiveMatchesDoNot(){String safe=CapabilityModels.encode(GatewaySafeView.value("configuration",Map.of("headers",List.of(Map.of("key","Authorization","matchType","EQUAL","matchValue","credential")),"headerControl",Map.of("key","x-label","value","ordinary"))));assertTrue(safe.contains("Authorization"));assertTrue(safe.contains("x-label"));assertTrue(safe.contains("ordinary"));assertFalse(safe.contains("credential"));}
 @Test void customMapsReplaceSoASettingCanBeRemovedFromEitherFrontend(){var original=Map.of("name","r","customLabels",Map.of("kept","yes","removed","yes"),"customConfigs",Map.of("secret","fixture","comment","old"));var update=Map.of("customLabels",Map.of("kept","yes"),"customConfigs",Map.of("secret",GatewaySafeView.HIDDEN,"comment","new"));var merged=GatewayInventory.map(ConsoleMaskedEdit.merge(original,update));assertFalse(GatewayInventory.map(merged.get("customLabels")).containsKey("removed"));assertEquals("fixture",GatewayInventory.map(merged.get("customConfigs")).get("secret"));assertEquals("new",GatewayInventory.map(merged.get("customConfigs")).get("comment"));assertEquals("r",merged.get("name"));}

 @Test void modelRenameRemovesTheOldMappingAndKeepsUnrelatedModels(){
  var original=Map.of("upstreams",List.of(Map.of("provider","maas","weight",100,"modelMapping",Map.of("old","old-model","other","other-model"))));
  var desired=Map.of("upstreams",List.of(Map.of("provider","maas","weight",100,"modelMapping",Map.of("new","new-model","other","other-model"))));
  var merged=GatewayInventory.map(ConsoleMaskedEdit.merge(original,desired));
  var upstream=GatewayInventory.map(((List<?>)merged.get("upstreams")).get(0));
  assertEquals(Map.of("new","new-model","other","other-model"),upstream.get("modelMapping"));
 }
}
