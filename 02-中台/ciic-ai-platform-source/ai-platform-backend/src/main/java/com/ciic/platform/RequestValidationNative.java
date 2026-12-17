package com.ciic.platform;

import java.nio.charset.StandardCharsets;
import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** Bounded business schemas translated only during publication, never in the call path. */
final class RequestValidationNative {
    private static final Set<String> TYPES=Set.of("object","array","string","integer","number","boolean","null");
    private static final Set<String> KEYS=Set.of("type","properties","required","items","enum","additionalProperties","minLength","maxLength","minItems","maxItems","minimum","maximum","description","title");
    final CapabilityNativeAdapter n;
    RequestValidationNative(CapabilityNativeAdapter n){this.n=n;}

    static void validate(RequestValidation policy,CapturePlans.Protocol protocol){
        if(policy==null)return;
        if(policy.maxRequestBytes()!=null&&(policy.maxRequestBytes()<1024||policy.maxRequestBytes()>16777216))throw invalid("校验路由请求上限须1KiB至16MiB");
        if(protocol==CapturePlans.Protocol.MCP_STREAMABLE_HTTP)throw invalid("MCP正文校验由协议模块处理");
        if(policy.bodySchema()==null&&policy.headerSchema()==null)throw invalid("必须声明正文或请求头Schema");
        if(encode(policy).getBytes(StandardCharsets.UTF_8).length>32768)throw invalid("校验Schema最多32KiB");
        int[] nodes={0};
        for(var schema:Arrays.asList(policy.bodySchema(),policy.headerSchema()))if(schema!=null){
            if(!"object".equals(schema.get("type")))throw invalid("根Schema必须声明object类型");
            schema(schema,0,nodes);
        }
        if(policy.headerSchema()!=null&&policy.headerSchema().get("properties") instanceof Map<?,?> properties)
            for(Object name:properties.keySet())if(!(name instanceof String key)||!key.matches("[a-z0-9!#$%&'*+.^_`|~-]{1,128}"))throw invalid("请求头Schema字段须小写合法头名称");
    }
    private static void schema(Map<?,?> schema,int depth,int[] nodes){
        if(depth>16||++nodes[0]>1024)throw invalid("Schema嵌套或节点过多");
        for(Object key:schema.keySet())if(!KEYS.contains(key))throw invalid("暂不支持该Schema关键字或外部引用");
        Object type=schema.get("type");
        if(!(type instanceof String name)||!TYPES.contains(name))throw invalid("Schema须声明支持的类型");
        if(schema.containsKey("properties")){
            if(!"object".equals(type)||!(schema.get("properties") instanceof Map<?,?> properties))throw invalid("properties仅用于对象");
            for(var entry:properties.entrySet()){
                if(!(entry.getKey() instanceof String key)||key.isEmpty()||key.length()>128||!(entry.getValue() instanceof Map<?,?> child))throw invalid("Schema属性无效");
                schema(child,depth+1,nodes);
            }
        }
        if(schema.containsKey("required")){
            if(!"object".equals(type)||!(schema.get("required") instanceof List<?> required)||required.size()>256)throw invalid("required仅用于对象字段列表");
            var unique=new HashSet<Object>();
            for(Object value:required)if(!(value instanceof String key)||key.isEmpty()||key.length()>128||!unique.add(value))throw invalid("required字段无效或重复");
        }
        if(schema.containsKey("items")){
            if(!"array".equals(type)||!(schema.get("items") instanceof Map<?,?> child))throw invalid("items仅用于数组Schema");
            schema(child,depth+1,nodes);
        }
        if(schema.containsKey("additionalProperties")&&(!"object".equals(type)||!(schema.get("additionalProperties") instanceof Boolean)))throw invalid("additionalProperties须对象布尔规则");
        if(schema.containsKey("enum")&&(!(schema.get("enum") instanceof List<?> values)||values.isEmpty()||values.size()>256))throw invalid("enum须非空有界列表");
        bound(schema,"minLength","maxLength","string");bound(schema,"minItems","maxItems","array");
        if(schema.containsKey("minimum")||schema.containsKey("maximum")){
            if(!Set.of("number","integer").contains(type))throw invalid("数值边界仅用于数值类型");
            for(String key:List.of("minimum","maximum"))if(schema.containsKey(key)&&(!(schema.get(key) instanceof Number number)||!Double.isFinite(number.doubleValue())))throw invalid("数值边界无效");
            if(schema.containsKey("minimum")&&schema.containsKey("maximum")&&new java.math.BigDecimal(schema.get("minimum").toString()).compareTo(new java.math.BigDecimal(schema.get("maximum").toString()))>0)throw invalid("数值上下界颠倒");
        }
        for(String key:List.of("title","description"))if(schema.containsKey(key)&&(!(schema.get(key) instanceof String text)||text.length()>1024))throw invalid("Schema说明无效");
    }
    private static void bound(Map<?,?> schema,String low,String high,String type){
        for(String key:List.of(low,high))if(schema.containsKey(key)){
            Object value=schema.get(key);
            if(!type.equals(schema.get("type"))||!(value instanceof Number number)||!Double.isFinite(number.doubleValue())||number.doubleValue()<0||number.doubleValue()>16777216||number.doubleValue()!=Math.rint(number.doubleValue()))throw invalid("长度或数量边界无效");
        }
        if(schema.containsKey(low)&&schema.containsKey(high)&&((Number)schema.get(low)).longValue()>((Number)schema.get(high)).longValue())throw invalid("长度或数量上下界颠倒");
    }
    String name(Interface i){return "platform-validation-"+n.hashing.digest(i.interfaceId()).substring(0,32);}
    void verifyConfiguration(){try{new TrialPluginArtifact().verify(n.requestValidationPluginUrl,"request-validation-gate-v1");}catch(ApiException e){throw new ApiException(503,"VALIDATION_ARTIFACT_UNCONFIGURED","请求校验固定摘要/ABI适配产物尚未配置");}}
    static RequestValidation effective(Interface i){
        var p=i.requestValidation();if(!MessageTransformNative.requestBody(i.messageTransform()))return p;
        var header=new LinkedHashMap<String,Object>();if(p!=null&&p.headerSchema()!=null)header.putAll(p.headerSchema());else header.put("type","object");
        var properties=new LinkedHashMap<String,Object>();if(header.get("properties") instanceof Map<?,?> map)for(var e:map.entrySet())properties.put(e.getKey().toString(),e.getValue());
        var jsonType=Map.of("type","string","pattern","^[aA][pP][pP][lL][iI][cC][aA][tT][iI][oO][nN]/[jJ][sS][oO][nN]([ \t]*;.*)?$");
        var old=properties.get("content-type");properties.put("content-type",old==null?jsonType:Map.of("allOf",List.of(old,jsonType)));header.put("properties",properties);
        var required=new ArrayList<Object>();if(header.get("required") instanceof List<?> list)required.addAll(list);if(!required.contains("content-type"))required.add("content-type");header.put("required",required);
        int bytes=MessageTransformNative.limit(i.messageTransform());if(p!=null&&(p.bodySchema()!=null||p.maxRequestBytes()!=null))bytes=Math.min(bytes,p.maxRequestBytes()==null?1048576:p.maxRequestBytes());
        return new RequestValidation(p!=null&&p.bodySchema()!=null?p.bodySchema():Map.of("type","object"),header,bytes);
    }
    void apply(Map<String,Object> job,Interface i,Runnable lease){
        var policy=effective(i);if(policy==null){remove(job,i,lease);return;}
        validate(i.requestValidation(),i.protocol());verifyConfiguration();
        var spec=spec(policy,n.formalNames(i),true);
        n.step(job,"validation:"+i.interfaceId(),n.wasm+name(i),current->n.resource("extensions.higress.io/v1alpha1","WasmPlugin",name(i),(String)job.get("capability_id"),spec,Map.of()),false,lease);
    }
    Map<String,Object> spec(RequestValidation policy,List<String> routes,boolean enabled){
        var config=new LinkedHashMap<String,Object>();config.put("max_request_bytes",policy.maxRequestBytes()==null?1048576:policy.maxRequestBytes());
        if(policy.bodySchema()!=null)config.put("body_schema",policy.bodySchema());
        if(policy.headerSchema()!=null)config.put("header_schema",policy.headerSchema());
        config.put("rejected_code",422);config.put("rejected_msg","{\"error\":{\"code\":\"REQUEST_VALIDATION_FAILED\"}}");
        String path=java.net.URI.create(n.requestValidationPluginUrl).getPath(),sha=path.substring(path.length()-69,path.length()-5);
        return Map.of("url",n.requestValidationPluginUrl,"sha256",sha,"phase","AUTHN","priority",220,"failStrategy","FAIL_CLOSE","defaultConfigDisable",true,"matchRules",List.of(Map.of("ingress",routes,"configDisable",!enabled,"config",config)));
    }
    String previewName(Map<String,Object> job,Interface i){return "platform-validation-"+n.hashing.digest(List.of(job.get("id"),i.key())).substring(0,32);}
    void preview(Map<String,Object> job,Interface i,Runnable lease){
        var p=effective(i);if(p==null)return;var spec=spec(p,List.of(n.hidden(job,i)),true);
        n.step(job,"validation-preview:"+i.key(),n.wasm+previewName(job,i),current->n.resource("extensions.higress.io/v1alpha1","WasmPlugin",previewName(job,i),(String)job.get("capability_id"),spec,Map.of()),false,lease);
    }
    void cleanPreview(Map<String,Object> job,Interface i,Runnable lease){n.step(job,"validation-preview-clean:"+i.key(),n.wasm+previewName(job,i),current->null,false,lease);}
    void remove(Map<String,Object> job,Interface i,Runnable lease){
        boolean seen=effective(i)!=null||n.catalog.db.queryForList("SELECT snapshot_json FROM capability_revision WHERE capability_id=?",job.get("capability_id")).stream().anyMatch(r->decode(r.get("snapshot_json").toString()).interfaces().stream().anyMatch(old->old.interfaceId().equals(i.interfaceId())&&effective(old)!=null));
        if(seen)n.step(job,"validation-remove:"+i.interfaceId(),n.wasm+name(i),current->null,false,lease);
    }
}
