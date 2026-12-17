package com.ciic.platform;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static com.ciic.platform.CapabilityModels.Probe;

/** Correlates one formatter initialization; a generic 200 is not publication evidence. */
final class RestMcpInitialization {
 static final String TEMPLATE_ID="platform-readiness";
 private static final JsonMapper JSON=JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
   .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
 private static final String BODY="""
   {"jsonrpc":"2.0","id":"%s","method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"platform-readiness","version":"1"}}}
   """.strip();

 private RestMcpInitialization(){}

 // Keep the archived revision shape exactly as it was; only on-wire attempts get a fresh ID.
 static Probe template(){return new Probe("POST",BODY.formatted(TEMPLATE_ID),200,true);}
 static Attempt attempt(){String id=UUID.randomUUID().toString();return new Attempt(id,BODY.formatted(id));}
 record Attempt(String id,String body){boolean ready(String response,String expected){return matches(response,id,expected);}}

 static boolean matches(String body,String id,String expected){
  try{
   var matched=frames(body).stream().filter(node->node.path("id").isString()&&id.equals(node.path("id").asText())).toList();
   if(matched.size()!=1)return false;
   var frame=matched.getFirst();var result=frame.path("result");var name=result.path("serverInfo").path("name");
   return "2.0".equals(frame.path("jsonrpc").asText())&&!frame.has("error")&&!result.path("isError").asBoolean(false)
     &&name.isString()&&expected.equals(name.asText());
  }catch(JacksonException bad){return false;}
 }

 private static List<JsonNode> frames(String body){
  if(body.stripLeading().startsWith("{"))return List.of(JSON.readTree(body));
  var frames=new ArrayList<JsonNode>();var data=new StringBuilder();boolean hasData=false;
  for(var line:body.lines().toList()){
   if(line.isEmpty()){
    if(hasData)frames.add(JSON.readTree(data.toString()));
    data.setLength(0);hasData=false;
   }else if(line.startsWith("data:")||line.equals("data")){
    String value=line.length()>5?line.substring(5):"";
    if(hasData)data.append('\n');
    data.append(value.startsWith(" ")?value.substring(1):value);hasData=true;
   }
  }
  // A partially received RPC must not make a previous matching result appear unique.
  return hasData?List.of():frames;
 }
}
