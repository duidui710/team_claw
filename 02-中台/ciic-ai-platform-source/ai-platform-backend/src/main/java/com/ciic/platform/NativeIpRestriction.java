package com.ciic.platform;

import java.net.*;
import java.util.*;

/** Safe field conversion for the native IP restriction form; gateway remains authoritative. */
final class NativeIpRestriction {
 private NativeIpRestriction() {}
 static ApiException complex(){return new ApiException(409,"IP_RESTRICTION_CONFIG_COMPLEX","当前IP规则包含此表单无法安全维护的字段，请使用高级策略配置。");}
 static void checkSettings(Map<String,Object> original){
  if(!Set.of("ip_source_type","ip_header_name","allow","deny","status","message").containsAll(original.keySet()))throw complex();
  for(String key:List.of("allow","deny"))if(original.containsKey(key)){
   if(!(original.get(key) instanceof List<?> values))throw complex();
   for(Object value:values)if(!(value instanceof String text)||text.contains("\n")||text.contains("\r"))throw complex();
  }
  if(original.get("ip_source_type")!=null&&!Set.of("origin-source","header").contains(original.get("ip_source_type")))throw complex();
  if(original.get("ip_header_name")!=null&&!(original.get("ip_header_name") instanceof String)||original.get("message")!=null&&!(original.get("message") instanceof String)||original.get("status")!=null&&!(original.get("status") instanceof Number))throw complex();
 }
 static void address(String value){
  if(value==null||value.isBlank()||value.length()>80)throw CapabilityModels.invalid("IP地址或网段格式不正确");
  String[] parts=value.split("/",-1);if(parts.length>2||!parts[0].matches("[0-9a-fA-F:.]+"))throw CapabilityModels.invalid("IP地址或网段格式不正确");
  if(!parts[0].contains(":")){EntryProtectionNative.ipv4(value);return;}
  try{InetAddress.getByName(parts[0]);if(parts.length==2&&(!parts[1].matches("0|[1-9][0-9]{0,2}")||Integer.parseInt(parts[1])>128))throw new IllegalArgumentException();}catch(Exception e){throw CapabilityModels.invalid("IPv6地址或网段格式不正确");}
 }
 static Map<String,Object> settings(Map<String,Object> original,Map<String,Object> fields){
  checkSettings(original);if(fields==null||!Set.of("enabled","sourceType","headerName","allow","deny","statusCode","message").containsAll(fields.keySet())||!(fields.get("enabled") instanceof Boolean))throw CapabilityModels.invalid("IP访问规则格式不正确");
  Object source=fields.get("sourceType");if(source!=null&&!Set.of("origin-source","header").contains(source))throw CapabilityModels.invalid("IP来源不正确");
  Object header=fields.get("headerName");if(header!=null&&(!(header instanceof String text)||text.length()>128||!text.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+")))throw CapabilityModels.invalid("请求头名称格式不正确");
  Object status=fields.get("statusCode");if(status!=null&&(!(status instanceof Integer code)||code<100||code>599))throw CapabilityModels.invalid("拒绝状态码须为100至599的整数");
  Object message=fields.get("message");if(message!=null&&(!(message instanceof String text)||text.length()>4096))throw CapabilityModels.invalid("返回信息过长");
  var result=new LinkedHashMap<>(original);
  for(String field:List.of("allow","deny")){
   if(!(fields.get(field) instanceof List<?> values)||values.size()>500)throw CapabilityModels.invalid("IP地址列表格式不正确或数量过多");
   var items=new ArrayList<String>();for(Object value:values){if(!(value instanceof String text))throw CapabilityModels.invalid("IP地址列表格式不正确");address(text);items.add(text);}
   if(items.isEmpty())result.remove(field);else result.put(field,items);
  }
  if(source==null)result.remove("ip_source_type");else result.put("ip_source_type",source);
  if(header==null)result.remove("ip_header_name");else result.put("ip_header_name",ConsoleMaskedEdit.merge(original.get("ip_header_name"),header));
  if(status==null)result.remove("status");else result.put("status",status);
  if(message==null)result.remove("message");else result.put("message",ConsoleMaskedEdit.merge(original.get("message"),message));
  validatePolicy(result,Boolean.TRUE.equals(fields.get("enabled")));
  return result;
 }
 static void validatePolicy(Map<String,Object> config,boolean enabled){
  if(!enabled)return;
  Object allow=config.get("allow"),deny=config.get("deny");if(allow!=null&&!(allow instanceof List<?>)||deny!=null&&!(deny instanceof List<?>))throw CapabilityModels.invalid("IP地址列表格式不正确");
  var allowed=allow instanceof List<?> values?values:List.of();var denied=deny instanceof List<?> values?values:List.of();
  if(allowed.isEmpty()==denied.isEmpty())throw CapabilityModels.invalid("启用时必须选择允许名单或拒绝名单，不能同时为空或同时填写");
  for(Object entry:allowed)if(entry instanceof String text)address(text);else throw CapabilityModels.invalid("IP地址列表格式不正确");
  for(Object entry:denied)if(entry instanceof String text)address(text);else throw CapabilityModels.invalid("IP地址列表格式不正确");
 }
 static void validateNative(Map<String,Object> document){
  if(document==null)throw CapabilityModels.invalid("缺少IP访问配置");
  Object raw=document.get("configurations");if(!(raw instanceof Map<?,?>))raw=document.get("rawConfigurations");
  validatePolicy(ConsoleResourceConfigurations.settings(raw),!Boolean.FALSE.equals(document.get("enabled")));
 }
}
