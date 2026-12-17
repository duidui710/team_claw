package com.ciic.platform;
import java.util.*;
/** Native typed forms may omit read-only fields. They must never change or inject their values. */
final class ConsoleReadSnapshot {
 static boolean matches(Object actual,Object submitted){
  if(submitted instanceof Map<?,?> partial){if(!(actual instanceof Map<?,?> full))return false;for(var e:partial.entrySet())if(!full.containsKey(e.getKey())||!matches(full.get(e.getKey()),e.getValue()))return false;return true;}
  return Objects.equals(actual,submitted);
 }
}
