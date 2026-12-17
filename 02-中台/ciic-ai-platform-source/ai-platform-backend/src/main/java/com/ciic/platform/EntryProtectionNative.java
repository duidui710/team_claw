package com.ciic.platform;

import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** Route-scoped IP and request controls compiled into gateway plugin configuration. */
final class EntryProtectionNative {
    final CapabilityNativeAdapter n;
    EntryProtectionNative(CapabilityNativeAdapter n){this.n=n;}
    static boolean nonempty(List<?> values){return values!=null&&!values.isEmpty();}
    static void validate(IpAccess ip,RequestBlocking block){
        if(ip!=null){
            if(nonempty(ip.allowCidrs())==nonempty(ip.denyCidrs()))throw invalid("IP策略须声明白名单或黑名单，不能同时声明");
            for(var list:Arrays.asList(ip.allowCidrs(),ip.denyCidrs()))if(list!=null){
                if(list.size()>64||new HashSet<>(list).size()!=list.size())throw invalid("IP列表过多或重复");
                for(String value:list)NativeIpRestriction.address(value);
            }
            ipConfig(ip);
        }
        if(block!=null){
            if(!nonempty(block.urlContains())&&!nonempty(block.urlEquals())&&!nonempty(block.headerContains())&&!nonempty(block.bodyContains()))throw invalid("请求屏蔽须至少一个URL、请求头或正文条件");
            for(var list:Arrays.asList(block.urlContains(),block.urlEquals(),block.headerContains(),block.bodyContains()))if(list!=null){
                if(list.size()>64||new HashSet<>(list).size()!=list.size())throw invalid("屏蔽列表过多或重复");
                for(String value:list)if(value==null||value.isBlank()||value.length()>256||value.chars().anyMatch(c->c<32||c==127))throw invalid("屏蔽条件须非空有界字符串");
            }
            if(block.urlEquals()!=null)for(String value:block.urlEquals())if(!value.startsWith("/"))throw invalid("精确URL须原始相对请求目标");
            if(requiresExactExtension(block))RequestTargetBlockNative.validate(block.urlEquals(),blockStatus(block),blockCaseSensitive(block));
            if(block.statusCode()!=null&&(block.statusCode()<100||block.statusCode()>599))throw invalid("拒绝状态码须为100至599的整数");
        }
    }
    static Map<String,Object> ipConfig(IpAccess ip){
        var fields=new LinkedHashMap<String,Object>();
        fields.put("enabled",true);
        fields.put("allow",ip.allowCidrs()==null?List.of():ip.allowCidrs());
        fields.put("deny",ip.denyCidrs()==null?List.of():ip.denyCidrs());
        fields.put("sourceType",ip.sourceType()==null?"origin-source":ip.sourceType());
        if(ip.headerName()!=null&&!"header".equals(ip.sourceType()))throw invalid("选择请求头作为来源后才能指定来源头");
        fields.put("headerName",ip.headerName());
        fields.put("statusCode",ip.statusCode()==null?403:ip.statusCode());
        fields.put("message",ip.message()==null?"IP_ACCESS_DENIED":ip.message());
        return NativeIpRestriction.settings(Map.of(),fields);
    }
    static void ipv4(String value){
        if(value==null||value.length()>18||!value.matches("[0-9./]+"))throw invalid("首期IP规则仅支持IPv4地址或CIDR");
        String[] parts=value.split("/",-1);if(parts.length>2)throw invalid("IPv4 CIDR无效");
        String[] octets=parts[0].split("\\.",-1);if(octets.length!=4)throw invalid("IPv4地址无效");
        for(String octet:octets)if(!octet.matches("0|[1-9][0-9]{0,2}")||Integer.parseInt(octet)>255)throw invalid("IPv4地址无效");
        if(parts.length==2&&(!parts[1].matches("0|[1-9][0-9]?")||Integer.parseInt(parts[1])>32))throw invalid("IPv4前缀无效");
    }
    String name(Interface i,String kind){return "platform-"+kind+"-"+n.hashing.digest(i.interfaceId()).substring(0,32);}
    static final String EXACT_RUNTIME_UNVERIFIED = "REQUEST_TARGET_BLOCK_RUNTIME_UNVERIFIED";

    static void verifyExactRuntime(NativeGatewayConnection.Mode mode,RequestBlocking policy){
        // A valid artifact is not a data-plane guarantee. In 2.2.5 a cold download failure
        // left the route callable on both replicas, despite the native FAIL_CLOSE flag.
        if(mode==NativeGatewayConnection.Mode.KUBERNETES&&requiresExactExtension(policy))
            throw new ApiException(409,EXACT_RUNTIME_UNVERIFIED,
                "本次未发布：精确 URL 屏蔽独立启用时，网关插件首次加载失败可能放行请求。现有生效配置未被本次预检修改。");
    }
    void verifyConfiguration(Interface i){
        verifyExactRuntime(n.connection.mode,i.requestBlocking());
        if(i.ipAccess()!=null)artifact(n.ipAccessPluginUrl,"ip-restriction/2.0.3");
        var rules=blockRules(i.requestBlocking());
        if(!rules.official().isEmpty())artifact(n.requestBlockingPluginUrl,"request-block/2.0.0");
        if(!rules.exact().isEmpty())RequestTargetBlockNative.artifact(n.requestTargetBlockPluginUrl).verify();
        if(RouteCors.usePlugin(i.cors()))artifact(corsUrl(),"cors/2.0.4");
    }
    String corsUrl(){return n.ipAccessPluginUrl.replaceFirst("/ip-restriction/2\\.0\\.3/plugin\\.wasm$","/cors/2.0.4/plugin.wasm");}
    private static void artifact(String value,String path){
        try{var uri=java.net.URI.create(value);if(!Set.of("http","https").contains(uri.getScheme())||uri.getHost()==null||uri.getUserInfo()!=null||uri.getQuery()!=null||uri.getFragment()!=null||!uri.getPath().endsWith("/"+path+"/plugin.wasm"))throw new IllegalArgumentException();}
        catch(Exception e){throw new ApiException(503,"ENTRY_PROTECTION_UNCONFIGURED","入口安全固定版本原生插件尚未配置");}
    }
    void apply(Map<String,Object> job,Interface i,Runnable lease){
        validate(i.ipAccess(),i.requestBlocking());
        verifyExactRuntime(n.connection.mode,i.requestBlocking());
        if(i.ipAccess()!=null){
            put(job,i,"ip",n.ipAccessPluginUrl,"AUTHN",280,ipConfig(i.ipAccess()),lease);
        }else remove(job,i,"ip",lease);
        var rules=blockRules(i.requestBlocking());
        if(rules.official().isEmpty())remove(job,i,"block",lease);
        else put(job,i,"block",n.requestBlockingPluginUrl,"AUTHN",270,rules.official(),lease);
        String exactKind=RequestTargetBlockNative.KIND;
        if(rules.exact().isEmpty())remove(job,i,exactKind,lease);
        else {
            String name=name(i,exactKind),path=n.wasm+name;
            var spec=RequestTargetBlockNative.artifact(n.requestTargetBlockPluginUrl).spec(n.formalNames(i),rules.exact());
            n.step(job,exactKind+":"+i.interfaceId(),path,current->{
                requireBound(job,path,current);
                return n.resource("extensions.higress.io/v1alpha1","WasmPlugin",name,(String)job.get("capability_id"),spec,Map.of());
            },false,lease);
        }
        if(RouteCors.usePlugin(i.cors())){
            // Answer browser preflight before application authentication evaluates the business request.
            put(job,i,"cors",corsUrl(),"AUTHN",340,RouteCors.pluginConfiguration(i.cors()),lease);
        }else remove(job,i,"cors",lease);
    }
    private void put(Map<String,Object> job,Interface i,String kind,String url,String phase,int priority,Map<String,Object> config,Runnable lease){
        var spec=Map.<String,Object>of("url",url,"phase",phase,"priority",priority,"failStrategy","FAIL_CLOSE","defaultConfigDisable",true,"matchRules",List.of(Map.of("ingress",n.formalNames(i),"configDisable",false,"config",config)));
        n.step(job,kind+":"+i.interfaceId(),n.wasm+name(i,kind),current->n.resource("extensions.higress.io/v1alpha1","WasmPlugin",name(i,kind),(String)job.get("capability_id"),spec,Map.of()),false,lease);
    }
    private static boolean requiresExactExtension(RequestBlocking p){return p!=null&&nonempty(p.urlEquals())&&!nonempty(p.urlContains());}
    private static int blockStatus(RequestBlocking p){return p.statusCode()==null?403:p.statusCode();}
    private static boolean blockCaseSensitive(RequestBlocking p){return p.caseSensitive()==null||p.caseSensitive();}
    record BlockRules(Map<String,Object> official,Map<String,Object> exact){}
    static BlockRules blockRules(RequestBlocking p){
        if(p==null)return new BlockRules(Map.of(),Map.of());
        boolean extension=requiresExactExtension(p);
        var official=new LinkedHashMap<String,Object>();
        if(nonempty(p.urlContains()))official.put("block_urls",List.copyOf(p.urlContains()));
        if(!extension&&nonempty(p.urlEquals()))official.put("block_exact_urls",List.copyOf(p.urlEquals()));
        if(nonempty(p.headerContains()))official.put("block_headers",List.copyOf(p.headerContains()));
        if(nonempty(p.bodyContains()))official.put("block_bodies",List.copyOf(p.bodyContains()));
        var response=Map.<String,Object>of("case_sensitive",blockCaseSensitive(p),"blocked_code",blockStatus(p),"blocked_message","{\"error\":{\"code\":\"REQUEST_BLOCKED\"}}");
        if(!official.isEmpty())official.putAll(response);
        var exact=new LinkedHashMap<String,Object>();
        if(extension){exact.put("block_exact_urls",List.copyOf(p.urlEquals()));exact.putAll(response);}
        return new BlockRules(Map.copyOf(official),Map.copyOf(exact));
    }
    private static boolean enabled(Interface i,String kind){
        return switch(kind){case "ip"->i.ipAccess()!=null;case "block"->!blockRules(i.requestBlocking()).official().isEmpty();
            case RequestTargetBlockNative.KIND->requiresExactExtension(i.requestBlocking());case "cors"->RouteCors.usePlugin(i.cors());default->false;};
    }
    // This new extension never recognizes an existing object solely from its name or labels.
    private void requireBound(Map<String,Object> job,String path,Map<String,Object> current){
        if(current!=null&&n.catalog.db.queryForObject("SELECT COUNT(*) FROM capability_native_binding WHERE capability_id=? AND resource_path=? AND resource_uid=?",Integer.class,
            job.get("capability_id"),path,n.uid(current))!=1)throw new ApiException(409,"NATIVE_DRIFT","无法确认精确屏蔽插件属于该发布；未认领同名资源。");
    }
    void remove(Map<String,Object> job,Interface i,Runnable lease){
        for(String kind:List.of("ip","block",RequestTargetBlockNative.KIND,"cors"))remove(job,i,kind,lease);
    }
    private void remove(Map<String,Object> job,Interface i,String kind,Runnable lease){
        boolean seen=enabled(i,kind)||n.catalog.db.queryForList("SELECT snapshot_json FROM capability_revision WHERE capability_id=?",job.get("capability_id")).stream().anyMatch(r->decode(r.get("snapshot_json").toString()).interfaces().stream().anyMatch(old->old.interfaceId().equals(i.interfaceId())&&enabled(old,kind)));
        if(!seen)return;
        String path=n.wasm+name(i,kind);
        n.step(job,kind+"-remove:"+i.interfaceId(),path,current->{
            if(kind.equals(RequestTargetBlockNative.KIND))requireBound(job,path,current);
            return null;
        },false,lease);
    }
}
