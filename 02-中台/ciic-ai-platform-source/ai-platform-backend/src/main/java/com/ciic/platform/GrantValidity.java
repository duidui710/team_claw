package com.ciic.platform;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

/** Grant time is separate from credential generation and applied operation state. */
final class GrantValidity {
 static final long MAX_MILLIS=253402300799999L;
 static void validate(Instant from,Instant until){
  try{for(var i:Arrays.asList(from,until))if(i!=null&&(i.toEpochMilli()<0||i.toEpochMilli()>MAX_MILLIS||i.getNano()%1_000_000!=0))throw CapabilityModels.invalid("授权时间必须为UTC毫秒精度、1970至9999年范围");}catch(ArithmeticException e){throw CapabilityModels.invalid("授权时间超出支持范围");}
  if(until!=null&&until.toEpochMilli()==0)throw CapabilityModels.invalid("授权结束时间必须晚于1970年起点");
  if(from!=null&&until!=null&&!until.isAfter(from))throw CapabilityModels.invalid("授权结束时间必须晚于开始时间");
 }
 static Instant instant(Object value){if(value==null)return null;if(value instanceof Timestamp t)return t.toInstant();if(value instanceof java.time.LocalDateTime t)return t.toInstant(java.time.ZoneOffset.UTC);throw new IllegalStateException("Unexpected grant timestamp");}
 static Object sql(Instant value){return value==null?null:Timestamp.from(value);}
 static boolean permits(Map<String,Object> g,Instant now){var from=instant(g.get("valid_from"));var until=instant(g.get("expires_at"));return (from==null||!now.isBefore(from))&&(until==null||now.isBefore(until));}
 static String state(Map<String,Object> g,Instant now){var from=instant(g.get("valid_from"));var until=instant(g.get("expires_at"));if(from!=null&&now.isBefore(from))return "NOT_STARTED";if(until!=null&&!now.isBefore(until))return "EXPIRED";return from==null&&until==null?"PERMANENT":"IN_WINDOW";}
 static Map<String,Object> window(Map<String,Object> g){var out=new LinkedHashMap<String,Object>();var from=instant(g.get("valid_from"));var until=instant(g.get("expires_at"));if(from!=null)out.put("from_ms",from.toEpochMilli());if(until!=null)out.put("until_ms",until.toEpochMilli());return out;}
}
