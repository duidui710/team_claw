package com.ciic.platform;
import java.util.*;
/** Masked leaves reference only the same versioned position; secrets cannot move between array entries. */
final class ConsoleMaskedEdit {
 static Object merge(Object original,Object submitted){return merge(original,GatewaySafeView.value("configuration",original),submitted);}
 private static Object merge(Object original,Object safe,Object submitted){
  if(Objects.equals(safe,submitted))return original;
  if(submitted instanceof String text&&text.contains(GatewaySafeView.HIDDEN))throw conflict();
  if(submitted instanceof Map<?,?> next){var old=GatewayInventory.map(original);var visible=GatewayInventory.map(safe);var out=new LinkedHashMap<String,Object>(old);for(var e:next.entrySet()){String k=e.getKey().toString();if(Set.of("customConfigs","customLabels","properties","authN","modelMapping").contains(k)&&e.getValue() instanceof Map<?,?> replacement){var values=new LinkedHashMap<String,Object>();var previous=GatewayInventory.map(old.get(k));var masked=GatewayInventory.map(visible.get(k));for(var item:replacement.entrySet()){String name=item.getKey().toString();values.put(name,merge(previous.get(name),masked.get(name),item.getValue()));}out.put(k,values);}else out.put(k,merge(old.get(k),visible.get(k),e.getValue()));}return out;}
  if(submitted instanceof List<?> next){var old=original instanceof List<?> l?l:List.of();var visible=safe instanceof List<?> l?l:List.of();if(CapabilityModels.encode(next).contains(GatewaySafeView.HIDDEN)){if(old.size()!=next.size())throw conflict();for(int i=0;i<old.size();i++){var a=GatewayInventory.map(old.get(i));var b=GatewayInventory.map(next.get(i));for(String key:List.of("name","key","id"))if(a.containsKey(key)&&(!b.containsKey(key)||!Objects.equals(a.get(key),b.get(key))))throw conflict();}}var out=new ArrayList<Object>();for(int i=0;i<next.size();i++)out.add(merge(i<old.size()?old.get(i):null,i<visible.size()?visible.get(i):null,next.get(i)));return out;}
  return submitted;
 }
 private static ApiException conflict(){return new ApiException(409,"MASKED_FIELD_CHANGED","隐藏凭据只能保留原位置，不能重排或作为新值写入");}
}
