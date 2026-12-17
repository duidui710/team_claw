package com.ciic.platform;

import java.net.URI;
import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** Explicit browser origins in the platform contract, translated only at the native boundary. */
final class RouteCors {
    static boolean usePlugin(Cors c) { return c != null && EntryProtectionNative.nonempty(c.allowedOriginPatterns()); }

    static Map<String,Object> pluginConfiguration(Cors c) {
        return NativeCorsPolicy.settings(Map.of(),Map.of(
            "enabled",true,"origins",list(c.allowedOrigins()),"originPatterns",list(c.allowedOriginPatterns()),
            "methods",list(c.allowedMethods()),"headers",list(c.allowedHeaders()),"exposeHeaders",list(c.exposedHeaders()),
            "maxAge",c.maxAgeSeconds(),"allowCredentials",c.allowCredentials()));
    }

    private static <T> List<T> list(List<T> values) { return values == null ? List.of() : values; }

    static void validate(Cors c) {
        if(c==null)return;
        if((list(c.allowedOrigins()).isEmpty()&&!usePlugin(c))||list(c.allowedOrigins()).size()>16||c.allowCredentials()==null||c.maxAgeSeconds()==null||c.maxAgeSeconds()<0||c.maxAgeSeconds()>86400)throw invalid("跨域必须声明来源、凭据开关与0至86400秒预检缓存");
        if(usePlugin(c)){
            if(c.allowedOriginPatterns().size()>16||c.allowedOriginPatterns().stream().anyMatch(value->
                value==null||value.length()>256||!"*".equals(value)&&!value.matches("https?://[A-Za-z0-9.*:-]+(?:\\[[0-9*,]+])?")))
                throw invalid("来源模式须为HTTP或HTTPS来源，例如 https://*.example.com");
            pluginConfiguration(c);
        }
        var origins=new HashSet<String>();
        for(String s:list(c.allowedOrigins()))try {
            if(s==null||s.length()>256||s.contains("*")||s.chars().anyMatch(n->n<=32||n>=127))throw new IllegalArgumentException();
            var u=URI.create(s);
            if(!Set.of("http","https").contains(u.getScheme())||u.getHost()==null||u.getUserInfo()!=null||!u.getRawPath().isEmpty()||u.getRawQuery()!=null||u.getRawFragment()!=null||u.getPort()>65535||u.getPort()==0||!origins.add(s))throw new IllegalArgumentException();
        }catch(Exception e){throw invalid("跨域Origin必须是无通配符、路径或凭据的HTTP/HTTPS来源");}
        if(c.allowedMethods()==null||c.allowedMethods().isEmpty()||c.allowedMethods().size()>8||new HashSet<>(c.allowedMethods()).size()!=c.allowedMethods().size()||!Set.of("GET","HEAD","POST","PUT","PATCH","DELETE","OPTIONS").containsAll(c.allowedMethods()))throw invalid("跨域方法必须明确且无重复");
        headers(c.allowedHeaders());headers(c.exposedHeaders());
    }
    private static void headers(List<String> values) {
        if(values==null)return;
        if(values.size()>32)throw invalid("跨域Header数量超限");
        var unique=new HashSet<String>();
        for(String v:values)if(v==null||v.length()>128||!v.matches("[!#$%&'+.^_`|~0-9A-Za-z-]+")||!unique.add(v.toLowerCase(Locale.ROOT)))throw invalid("跨域Header名称无效或重复");
    }
    static void annotations(Cors c,Map<String,Object> a) {
        if(c==null)return;validate(c);
        if(usePlugin(c))return;
        a.put("higress.io/enable-cors","true");a.put("higress.io/cors-allow-origin",String.join(",",c.allowedOrigins()));a.put("higress.io/cors-allow-methods",String.join(",",c.allowedMethods()));
        a.put("higress.io/cors-allow-headers",String.join(",",c.allowedHeaders()==null?List.of():c.allowedHeaders()));a.put("higress.io/cors-expose-headers",String.join(",",c.exposedHeaders()==null?List.of():c.exposedHeaders()));
        a.put("higress.io/cors-allow-credentials",c.allowCredentials().toString());a.put("higress.io/cors-max-age",c.maxAgeSeconds().toString());
    }
}
