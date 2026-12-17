package com.ciic.platform;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ConfigurationVersionTest {
 private final KeyVault vault=new KeyVault("a".repeat(64),"b".repeat(64));
 @Test void objectOrderDoesNotChangeVersionEvenInsideLists(){
  var left=new LinkedHashMap<String,Object>();left.put("route",new LinkedHashMap<>(Map.of("name","fixture","path","/sample")));left.put("auth",List.of(new LinkedHashMap<>(Map.of("enabled",true,"consumers",List.of("a","b")))));
  var nested=new LinkedHashMap<String,Object>();nested.put("consumers",List.of("a","b"));nested.put("enabled",true);
  var route=new LinkedHashMap<String,Object>();route.put("path","/sample");route.put("name","fixture");
  var right=new LinkedHashMap<String,Object>();right.put("auth",List.of(nested));right.put("route",route);
  assertEquals(ConfigurationVersion.of(vault,left),ConfigurationVersion.of(vault,right));
 }
 @Test void changedValuesAndListOrderStillConflict(){
  var original=Map.of("path","/sample","rules",List.of("first","second"));
  assertNotEquals(ConfigurationVersion.of(vault,original),ConfigurationVersion.of(vault,Map.of("path","/other","rules",List.of("first","second"))));
  assertNotEquals(ConfigurationVersion.of(vault,original),ConfigurationVersion.of(vault,Map.of("path","/sample","rules",List.of("second","first"))));
 }
}
