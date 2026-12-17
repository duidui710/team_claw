package com.ciic.platform;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Signs trial attribution; it does not grant permission to invoke a gateway route. */
final class TrialGatewayContext {
    private final byte[] key;
    TrialGatewayContext(String hex){
        try{key=HexFormat.of().parseHex(hex);}catch(Exception e){throw new IllegalArgumentException("Invalid trial signing key");}
        if(key.length!=32)throw new IllegalArgumentException("Invalid trial signing key");
    }
    Map<String,String> headers(TrialPermissions.Admission a,String path,String method,String session,Instant now){
        return sign(a,path,method,session,now,false);
    }
    Map<String,String> publishedHeaders(TrialPermissions.Admission a,String path,String method,String session,Instant now){
        return sign(a,path,method,session,now,true);
    }
    private Map<String,String> sign(TrialPermissions.Admission a,String path,String method,String session,Instant now,boolean published){
        if(a==null||!(published?publishedTarget(a,path,method):validTarget(path,method))||session==null||session.length()>128||now==null)
            throw new IllegalArgumentException("Invalid trial signing context");
        var value=new LinkedHashMap<String,Object>();value.put("version",1);value.put("callId",a.callId());value.put("userId",a.userId());value.put("capabilityId",a.capabilityId());value.put("interfaceId",a.interfaceId());value.put("revisionId",a.revisionId());value.put("startedAt",a.startedAt());value.put("sessionId",session);value.put("path",path);value.put("method",method);value.put("expiresAtMs",now.plusSeconds(30).toEpochMilli());
        String raw=Base64.getUrlEncoder().withoutPadding().encodeToString(CapabilityModels.encode(value).getBytes(StandardCharsets.UTF_8));
        try{Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(key,"HmacSHA256"));String signature=HexFormat.of().formatHex(mac.doFinal(((published?"published-trial-context-v1\n":"trial-context-v1\n")+raw).getBytes(StandardCharsets.US_ASCII)));return Map.of("X-Platform-Trial-Context",raw,"X-Platform-Trial-Signature",signature);}catch(Exception e){throw new IllegalStateException("Trial signature unavailable");}
    }
    private static boolean publishedTarget(TrialPermissions.Admission a,String path,String method){
        if(path==null||!("GET".equals(method)||"POST".equals(method)))return false;
        String base=a.path();
        try{PublishedTrial.path(base);}catch(ApiException invalid){return false;}
        return base.equals(path)||("GET".equals(method)&&a.protocol().realtime()&&path.startsWith(base+"?model=")
            &&path.substring(base.length()+7).matches("(?:[A-Za-z0-9._~*+\\-]|%[A-F0-9]{2}){1,512}"));
    }
    private static boolean validTarget(String path,String method){
        if(path==null||!("GET".equals(method)||"POST".equals(method)))return false;
        String base="/_platform_trial/[A-Za-z0-9_-]{1,64}";
        return path.matches(base+"(?:/v1/chat/completions)?")
            || "GET".equals(method)&&path.matches(base+"\\?model=(?:[A-Za-z0-9._~-]|%[A-F0-9]{2}){1,128}");
    }
}
