package com.ciic.platform;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Set;

/** Historical browser bridge behavior for compatibility fixtures only. Never packaged in the market backend. */
final class RetiredNativeConsoleEditGuard {
 private RetiredNativeConsoleEditGuard() {}
 static void check(GatewayConsoleOperations ops,String method,String path,Object document){
  String clean=URLDecoder.decode(path.split("\\?",2)[0],StandardCharsets.UTF_8);
  String route="";
  if(Set.of("POST","PUT").contains(method)){
   var match=java.util.regex.Pattern.compile("/v1/(?:routes|ai/routes|mcpServer)(?:/([^/]+))?").matcher(clean);
   if(match.matches()&&!clean.equals("/v1/mcpServer/consumers")){
    ConsolePublishedRoutes.requireNativeEdit(ops,Objects.toString(GatewayInventory.map(document).get("name"),""));
    route=Objects.toString(match.group(1),"");
   }
  }
  if(clean.matches("/v1/ai/providers/platform-model-[^/]+")&&method.equals("PUT"))throw ConsolePublishedRoutes.editInCapability();
  if(clean.matches("/v1/routes/[^/]+/plugin-instances(?:/[^/]+)?")){
   String[] parts=clean.split("/");route=parts[3];
   // Application grants are edited by the dedicated authorization handler, not the shared policy form.
   if(method.equals("PUT")&&clean.equals(path.split("\\?",2)[0])&&parts.length==6&&parts[5].equals(ops.inventory.connection.authPlugin))return;
  }
  if(route.startsWith("ai-route-platform-route-")&&route.endsWith(".internal"))throw ConsolePublishedRoutes.editInCapability();
  ConsolePublishedRoutes.requireNativeEdit(ops,route);
 }
}
