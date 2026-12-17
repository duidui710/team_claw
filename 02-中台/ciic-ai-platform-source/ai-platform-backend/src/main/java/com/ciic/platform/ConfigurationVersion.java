package com.ciic.platform;

import java.util.*;

/** Stable version of live configuration; object-key order is not a configuration change. */
final class ConfigurationVersion {
 private ConfigurationVersion(){}
 static String of(KeyVault vault,Object value){return vault.fingerprint("gateway-configuration-v1\n"+CapabilityModels.encode(canonical(value)));}
 private static Object canonical(Object value){
  if(value instanceof Map<?,?> map){var sorted=new TreeMap<String,Object>();map.forEach((key,item)->sorted.put(Objects.toString(key),canonical(item)));return sorted;}
  if(value instanceof List<?> list)return list.stream().map(ConfigurationVersion::canonical).toList();
  return value;
 }
}
