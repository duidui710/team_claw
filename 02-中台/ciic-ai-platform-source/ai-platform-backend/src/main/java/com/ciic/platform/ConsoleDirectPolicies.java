package com.ciic.platform;

import java.util.*;

import static com.ciic.platform.CapabilityModels.*;
import static com.ciic.platform.GatewayInventory.map;

/** Policies installed directly on an existing interface. A single resource carries the live configuration and its editable representation. */
final class ConsoleDirectPolicies {
    private static final String POLICY = "console.ciic.com/interface-policy";
    private static final String SETTINGS = "console.ciic.com/policy-settings";
    private static final String SPEC_DIGEST = "console.ciic.com/policy-spec-digest";
    private static final String OWNER = "native-governance";
    private static final Map<String,String> PREFIXES = Map.of(
        "requestValidation", "validation", "messageTransform", "transform", "pathRewrite", "pathrewrite");
    private final GatewayConsoleOperations ops;

    ConsoleDirectPolicies(GatewayConsoleOperations ops) { this.ops = ops; }

    record Target(String name,String uid,String version,CapturePlans.Protocol protocol) {}
    record Binding(Target target,String field) {}

    private Target target(Map<String,Object> ingress) {
        var metadata=map(ingress.get("metadata"));
        var labels=map(metadata.get("labels"));
        String name=Objects.toString(metadata.get("name"),"");
        if(name.startsWith("platform-")||labels.containsKey("platform.ciic.com/capability")||
            !(metadata.get("uid") instanceof String uid)||!(metadata.get("resourceVersion") instanceof String version))return null;
        var protocol=name.startsWith("mcp-server-")?CapturePlans.Protocol.MCP_STREAMABLE_HTTP:
            name.startsWith("ai-route-")&&name.endsWith(".internal")?CapturePlans.Protocol.MODEL:CapturePlans.Protocol.HTTP;
        return new Target(name,uid,version,protocol);
    }

    private String name(Target target,String field) {
        return new PinnedRoutePlugin(ops.writer).name(PREFIXES.get(field),target.uid());
    }

    boolean owns(Map<String,Object> plugin) {
        var metadata=map(plugin.get("metadata"));
        var labels=map(metadata.get("labels"));
        return OWNER.equals(labels.get("platform.ciic.com/capability")) &&
            ops.inventory.connection.managedBy.equals(labels.get("platform.ciic.com/managed-by")) &&
            PREFIXES.containsKey(Objects.toString(map(metadata.get("annotations")).get(POLICY),""));
    }

    private Binding bind(Map<String,Object> plugin,Target actual) {
        if(!owns(plugin)||actual==null)return null;
        var metadata=map(plugin.get("metadata"));
        String field=map(metadata.get("annotations")).get(POLICY).toString();
        if(!name(actual,field).equals(metadata.get("name")))return null;
        if(!(metadata.get("ownerReferences") instanceof List<?> ownerReferences)||ownerReferences.stream().noneMatch(r->
            "Ingress".equals(map(r).get("kind"))&&actual.name().equals(map(r).get("name"))&&actual.uid().equals(map(r).get("uid"))))return null;
        return new Binding(actual,field);
    }

    Binding bind(Map<String,Object> plugin,String requestedTarget) {
        if(!owns(plugin))return null;
        var metadata=map(plugin.get("metadata"));
        if(!(metadata.get("ownerReferences") instanceof List<?> refs)||refs.size()!=1)return null;
        String route=Objects.toString(map(refs.getFirst()).get("name"),"");
        if(requestedTarget!=null&&!requestedTarget.equals(route))return null;
        return ops.ingressResources().stream().map(this::target).filter(Objects::nonNull).filter(r->route.equals(r.name()))
            .map(r->bind(plugin,r)).filter(Objects::nonNull).findFirst().orElse(null);
    }

    List<Map<String,Object>> templates(String route,Set<String> deployed) {
        if(route==null||route.startsWith("platform-"))return List.of();
        var selected=ops.ingressResources().stream().map(this::target).filter(Objects::nonNull).filter(r->route.equals(r.name())).findFirst();
        if(selected.isEmpty())return List.of();
        Target target=selected.get();
        var output=new ArrayList<Map<String,Object>>();
        for(String field:PREFIXES.keySet()) {
            if(deployed.contains(name(target,field))||
                field.equals("pathRewrite")&&!target.protocol().isHttp()||
                field.equals("requestValidation")&&target.protocol()==CapturePlans.Protocol.MCP_STREAMABLE_HTTP)continue;
            var annotations=Map.<String,Object>of(POLICY,field,ConsolePluginPolicies.TEMPLATE,true);
            output.add(resource(target,field,Map.of("defaultConfigDisable",true,"matchRules",List.of()),annotations));
        }
        return output;
    }

    private Map<String,Object> resource(Target target,String field,Map<String,Object> spec,Map<String,Object> annotations) {
        var result=new LinkedHashMap<>(ops.writer.resource("extensions.higress.io/v1alpha1","WasmPlugin",name(target,field),OWNER,spec,Map.of()));
        var meta=new LinkedHashMap<>(map(result.get("metadata")));
        meta.put("annotations",annotations);
        meta.put("ownerReferences",List.of(Map.of("apiVersion","networking.k8s.io/v1","kind","Ingress","name",target.name(),"uid",target.uid())));
        result.put("metadata",meta);
        return result;
    }

    Map<String,Object> instance(Map<String,Object> plugin,Binding binding,Map<String,Object> base) {
        var annotations=map(map(plugin.get("metadata")).get("annotations"));
        verifySpec(plugin,annotations);
        var doc=new LinkedHashMap<String,Object>();
        doc.put("policy",annotations.get(SETTINGS) instanceof String raw?GatewaySafeView.value("policy",ConsoleResourceConfigurations.settings(raw)):null);
        doc.put("liveConfiguration",base.get("configurations"));
        var result=new LinkedHashMap<>(base);
        result.put("configurations",doc);
        result.put("rawConfigurations",encode(doc));
        result.put("readOnly",false);
        result.put("managementMode","BUSINESS_POLICY");
        result.put("editScope","ROUTE");
        result.put("editTarget",binding.target().name());
        result.put("publicationRoute",binding.target().name());
        result.put("policyField",binding.field());
        result.put("protocol",binding.target().protocol().name());
        if(binding.field().equals("messageTransform"))result.put("headersAndQueryOnly",true);
        result.put("runtimeState",ConsolePluginPolicies.template(plugin)?"NOT_DEPLOYED":"DEPLOYED");
        result.put("version",version(plugin,binding.target()));
        return result;
    }

    private void verifySpec(Map<String,Object> plugin,Map<String,Object> annotations) {
        if(!ConsolePluginPolicies.template(plugin) && !ops.hashing.digest(plugin.get("spec")).equals(annotations.get(SPEC_DIGEST)))
            throw new ApiException(409,"NATIVE_DRIFT","规则生效配置已被其他操作修改，请核对后再编辑");
    }

    private String version(Map<String,Object> plugin,Target target){
        return ConfigurationVersion.of(ops.catalog.vault,List.of(target,GatewayConsistency.document(plugin),map(plugin.get("metadata")).getOrDefault("resourceVersion","")));
    }

    Map<String,Object> write(String actor,Map<String,Object> plugin,Binding binding,Map<String,Object> input) {
        if(!ops.catalog.access.isAdmin(actor))throw new ApiException(403,"FORBIDDEN","需要平台管理员权限");
        ops.authorize(actor,binding.target().name());
        if(!(input.get("enabled") instanceof Boolean enabled))throw invalid("须声明规则启停状态");
        var doc=ConsoleResourceConfigurations.settings(input.get("rawConfigurations"));
        if(!doc.containsKey("policy")||!Set.of("policy","liveConfiguration").containsAll(doc.keySet()))throw invalid("请通过业务表单设置接口规则");
        String id=KeyVault.id("native");
        try(var lease=new NativeMutationLease(ops.catalog.db,ops.catalog.tx).acquire(id)) {
            var selected=bind(plugin,binding.target().name());
            if(selected==null)throw new ApiException(409,"VERSION_CONFLICT","接口已变化，请刷新后重试");
            String resourceName=ConsoleManagedPlugins.name(plugin);
            String path=ops.writer.wasm+resourceName;
            var registered=ops.writer.request(path,"GET",null);
            var current=registered==null&&ConsolePluginPolicies.template(plugin)?plugin:registered;
            if(current==null||bind(current,selected.target())==null||!version(current,selected.target()).equals(input.get("version"))) {
                throw new ApiException(409,"VERSION_CONFLICT","接口或规则已变化，请重新打开表单");
            }
            var annotations=map(map(current.get("metadata")).get("annotations"));
            verifySpec(current,annotations);
            Object previous=annotations.get(SETTINGS) instanceof String raw?ConsoleResourceConfigurations.settings(raw):null;
            if(previous==null&&!enabled)return Map.of("operationId",id,"state","SUCCEEDED");
            Object policy=previous;
            Map<String,Object> spec;
            if(enabled){
                if(!(doc.get("policy") instanceof Map<?,?>))throw invalid("启用时填写规则设置");
                // Replace submitted fields while restoring masked values in their original positions.
                policy=map(ConsoleMaskedEdit.merge(Map.of("properties",map(previous)),
                    Map.of("properties",doc.get("policy")))).get("properties");
                ConsolePluginPolicies.validateFields(policy,ConsolePluginPolicies.typeAt(binding.field()));
                spec=spec(selected,policy,true);
                requireNoOverlap(binding,resourceName,spec);
            }else{
                spec=new LinkedHashMap<>(map(current.get("spec")));
                var rule=new LinkedHashMap<>(map(((List<?>)spec.get("matchRules")).getFirst()));
                rule.put("configDisable",true);
                spec.put("matchRules",List.of(rule));
            }
            var next=resource(selected.target(),binding.field(),spec,Map.of(POLICY,binding.field(),SETTINGS,encode(policy),SPEC_DIGEST,ops.hashing.digest(spec)));
            lease.renew();
            if(registered==null)ops.writer.request(ops.writer.wasm.substring(0,ops.writer.wasm.length()-1),"POST",next);
            else {
                var meta=map(next.get("metadata"));
                meta.put("resourceVersion",map(registered.get("metadata")).get("resourceVersion"));
                meta.put("uid",map(registered.get("metadata")).get("uid"));
                ops.writer.request(path,"PUT",next);
            }
            ops.catalog.audit(actor,"gateway.interface-policy.save",selected.target().name());
            return Map.of("operationId",id,"state","SUCCEEDED");
        }
    }

    private Map<String,Object> spec(Binding binding,Object policy,boolean enabled) {
        var n=ops.writer;
        var routes=List.of(binding.target().name());
        return switch(binding.field()) {
            case "requestValidation" -> {
                var validator=new RequestValidationNative(n);
                var p=n.json.convertValue(policy,RequestValidation.class);
                RequestValidationNative.validate(p,binding.target().protocol());
                validator.verifyConfiguration();
                yield validator.spec(p,routes,enabled);
            }
            case "messageTransform" -> {
                var transform=new MessageTransformNative(n);
                var p=n.json.convertValue(policy,MessageTransform.class);
                MessageTransformNative.validate(p,binding.target().protocol(),false);
                if(MessageTransformNative.body(p))throw invalid("已有接口此处支持请求头、查询参数和响应头转换。正文转换须通过带校验的发布流程。");
                transform.verifyConfiguration();
                yield pluginSpec(n.messageTransformPluginUrl,"","AUTHN",200,routes,MessageTransformNative.config(p),enabled);
            }
            case "pathRewrite" -> {
                if(!binding.target().protocol().isHttp())throw invalid("复杂路径改写仅用于HTTP接口");
                var p=n.json.convertValue(policy,PathRewrite.class);
                PathRewriteNative.validateRules(p);
                new PathRewriteNative(n).verify();
                yield pluginSpec(n.pathRewritePluginUrl,PathRewriteNative.SHA,"UNSPECIFIED_PHASE",100,routes,PathRewriteNative.config(p),enabled);
            }
            default -> throw invalid("无对应接口规则");
        };
    }

    private static Map<String,Object> pluginSpec(String url,String sha,String phase,int priority,List<String> routes,Map<String,Object> config,boolean enabled) {
        var spec=new LinkedHashMap<String,Object>();
        spec.put("url",url);
        if(!sha.isEmpty())spec.put("sha256",sha);
        spec.put("phase",phase);
        spec.put("priority",priority);
        spec.put("failStrategy","FAIL_CLOSE");
        spec.put("defaultConfigDisable",true);
        spec.put("matchRules",List.of(Map.of("ingress",routes,"configDisable",!enabled,"config",config)));
        return spec;
    }

    private void requireNoOverlap(Binding binding,String name,Map<String,Object> next) {
        var nativeName=switch(binding.field()) {case "requestValidation"->"request-validation";case "messageTransform"->"transformer";default->"nginx-rewrite-compatible";};
        for(var existing:ops.authPlugins()) {
            if(name.equals(ConsoleManagedPlugins.name(existing)))continue;
            var meta=map(existing.get("metadata"));
            var spec=map(existing.get("spec"));
            if(!nativeName.equals(map(meta.get("labels")).get("higress.io/wasm-plugin-name"))&&!Objects.equals(next.get("url"),spec.get("url")))continue;
            boolean overlaps=!Boolean.TRUE.equals(spec.get("defaultConfigDisable"));
            if(spec.get("matchRules") instanceof List<?> rules)for(var raw:rules) {
                var rule=map(raw);
                overlaps|=!Boolean.TRUE.equals(rule.get("configDisable"))&&
                    (!(rule.get("ingress") instanceof List<?> routes)||routes.isEmpty()||routes.contains(binding.target().name()));
            }
            if(overlaps)throw new ApiException(409,"POLICY_SCOPE_CONFLICT","已有同类生效规则，请在其原有范围编辑");
        }
    }
}
