package com.ciic.platform;

import java.net.URI;
import java.util.*;
import static com.ciic.platform.CapabilityModels.*;
import static com.ciic.platform.GatewayInventory.map;

/** One owned native plugin per policy family. Its rule list is the effective configuration. */
final class ScopedGovernance {
    private static final String PREFIX = "platform-scope-";
    private static final Map<String,String> TITLES = Map.of(
            "request-block","共享请求屏蔽", "ip-restriction","共享 IP 访问控制", "cors","共享跨域访问");
    private static final List<String> DIMENSIONS = List.of("domain","ingress","service");
    private final GatewayConsoleOperations ops;

    ScopedGovernance(GatewayConsoleOperations ops) { this.ops = ops; }
    static String pluginKind(String name) {
        if (name == null || !name.startsWith(PREFIX)) return "";
        String kind = name.substring(PREFIX.length());
        return TITLES.containsKey(kind) ? kind : "";
    }
    String kind(Map<String,Object> plugin) {
        String kind = pluginKind(ConsoleManagedPlugins.name(plugin));
        var labels = map(map(plugin.get("metadata")).get("labels"));
        return ops.inventory.connection.managedBy.equals(labels.get("platform.ciic.com/managed-by"))
                && "shared-governance".equals(labels.get("platform.ciic.com/capability")) ? kind : "";
    }
    static String title(String kind) { return TITLES.get(kind); }

    List<Map<String,Object>> matching(String actor,String target) {
        var route=map(ops.route(actor,target).get("configuration"));
        var domains=GatewayConsoleOperations.strings(route.get("domains"));
        var services=GatewayConsoleOperations.services(route);
        var items=new ArrayList<Map<String,Object>>();
        for(var plugin:ops.authPlugins()) {
            var type=kind(plugin);
            if(type.isEmpty())continue;
            for(var row:rows(plugin)) {
                var conditions=map(row.get("conditions"));
                var interfaces=list(conditions,"ingress");
                if(!interfaces.isEmpty()&&!interfaces.contains(target))continue;
                var selectedHosts=list(conditions,"domain");
                if(!selectedHosts.isEmpty()&&!domains.isEmpty()&&!domains.contains("higress-default-domain")&&
                    selectedHosts.stream().noneMatch(host->domains.stream().anyMatch(domain->
                        domain.equals(host)||domain.startsWith("*.")&&host.endsWith(domain.substring(1)))))continue;
                var selectedServices=list(conditions,"service");
                if(!selectedServices.isEmpty()&&!services.isEmpty()&&Collections.disjoint(selectedServices,services))continue;
                items.add(Map.of("id",row.get("id"),"name",row.get("title"),"title",title(type),
                    "conditions",conditions,"enabled",row.get("enabled")));
            }
        }
        return items;
    }

    List<Map<String,Object>> rows(Map<String,Object> plugin) {
        if (plugin == null) return new ArrayList<>();
        var config = map(map(plugin.get("spec")).get("defaultConfig"));
        if (!kind(plugin).equals(config.get("kind")) || !(config.get("rules") instanceof List<?> list))
            throw new ApiException(409,"SCOPED_POLICY_DRIFT","共享治理的原生配置格式已变化");
        return new ArrayList<>(list.stream().map(GatewayInventory::map).toList());
    }

    Map<String,Object> projection(Map<String,Object> plugin) {
        var output = new LinkedHashMap<String,Object>();
        for (var row : rows(plugin)) output.put(row.get("id").toString(), Map.of(
                "title", row.get("title"), "conditions", row.get("conditions"),
                "state", Boolean.TRUE.equals(row.get("enabled"))?"ACTIVE":"DISABLED",
                "settings",GatewaySafeView.value("configuration",row.get("settings"))));
        return output;
    }

    Map<String,Object> schema(Map<String,Object> plugin) {
        var rules = new LinkedHashMap<String,Object>();
        for(var row : rows(plugin)) {
            var fields = new LinkedHashMap<String,Object>();
            fields.put("title", Map.of("type","string","title","规则名称","maxLength",80));
            fields.put("conditions", section("生效条件", Map.of("ingress", lines("接口"),
                    "domain", lines("域名"), "service", lines("上游服务"))));
            fields.put("state", Map.of("type","string","title","规则状态","enum",List.of("ACTIVE","DISABLED"),
                    "enumNames",List.of("启用","停用")));
            fields.put("settings", section("规则设置", schemaFields(kind(plugin))));
            rules.put(row.get("id").toString(),section(row.get("title").toString(),fields));
        }
        return section("共享治理",Map.of("scopedRules",section("规则列表",rules)));
    }

    private static Map<String,Object> schemaFields(String kind) {
        return switch(kind) {
            case "request-block" -> Map.of("block_urls",lines("请求路径"),"block_headers",lines("请求头"),
                    "block_bodies",lines("请求正文"),"blocked_code",integer("拦截返回状态码",100,599),
                    "case_sensitive",Map.of("type","boolean","title","区分大小写"));
            case "ip-restriction" -> Map.of("ip_source_type",Map.of("type","string","title","IP 来源",
                    "enum",List.of("header","origin-source"),"enumNames",List.of("指定请求头","连接来源地址")),
                    "ip_header_name",Map.of("type","string","title","IP 来源请求头"),
                    "allow",lines("允许名单"),"deny",lines("拒绝名单"),"status",integer("拒绝返回状态码",100,599),
                    "message",Map.of("type","string","title","拒绝提示"));
            case "cors" -> Map.of("allow_origins",lines("允许的来源"),"allow_origin_patterns",lines("来源匹配模式"),
                    "allow_methods",lines("允许的请求方法"),"allow_headers",lines("允许的请求头"),
                    "expose_headers",lines("允许读取的响应头"),"allow_credentials",Map.of("type","boolean","title","允许携带凭据"),
                    "max_age",integer("预检缓存时长（秒）",0,Integer.MAX_VALUE));
            default -> throw invalid("无效规则类型");
        };
    }

    private static Map<String,Object> section(String title,Map<String,Object> fields) {
        return Map.of("type","object","title",title,"properties",fields);
    }

    private static Map<String,Object> lines(String title) {
        return Map.of("type","array","title",title,"items",Map.of("type","string"));
    }

    private static Map<String,Object> integer(String title,int min,int max) {
        return Map.of("type","integer","title",title,"minimum",min,"maximum",max);
    }

    Map<String,Object> create(String actor, String kind, String label, Map<String,Object> targets,
                              Boolean enabled, Map<String,Object> settings, String key) {
        ops.catalog.active(actor);
        if (!ops.catalog.access.isAdmin(actor)) throw new ApiException(403,"FORBIDDEN","需要平台管理员权限");
        if (kind == null || !TITLES.containsKey(kind) || key == null || key.isBlank() || key.length() > 200
                || enabled == null || targets == null || settings == null) throw invalid("请填写规则类型、名称、范围和配置");
        var selectors = selectors(targets);
        validateTargets(selectors);
        var normalized = settings(kind,enabled,settings);
        var catalog = ops.catalog;
        String id = "rule-"+catalog.vault.fingerprint(actor+"\0"+kind+"\0"+key).substring(0,32);
        var row = Map.<String,Object>of("id",id,"title",ruleTitle(label),"conditions",selectors,"enabled",enabled,"settings",normalized);
        String name=PREFIX+kind, operation=KeyVault.id("native");
        String path=ops.writer.wasm+name;
        try(var lease=new NativeMutationLease(catalog.db,catalog.tx).acquire(operation)) {
            var current = ops.writer.request(path,"GET",null);
            if (current!=null&&!kind.equals(kind(current)))
                throw new ApiException(409,"SCOPED_POLICY_OWNERSHIP","同名共享治理配置的归属不同");
            var rules = rows(current);
            for(var old:rules) {
                if (id.equals(old.get("id"))) {
                    if(!row.equals(old)) throw new ApiException(409,"IDEMPOTENCY_CONFLICT","此次提交已用于不同配置");
                    return result(name,id);
                }
                if (selectors.equals(old.get("conditions"))) throw invalid("相同类型和范围的规则已存在，请编辑已有规则");
            }
            if(rules.size()>=64) throw invalid("同类共享规则最多 64 条");
            rules.add(row);
            validateSize(rules);
            lease.renew();
            if(current==null) {
                String url=ops.writer.scopedGovernancePluginUrl;
                String sha="";
                try { sha=URI.create(url).getPath().replaceFirst("^.*/([a-f0-9]{64})\\.wasm$","$1"); }
                catch(RuntimeException ignored) { }
                if (!sha.matches("[a-f0-9]{64}")) throw new ApiException(503,"SCOPED_POLICY_NOT_CONFIGURED","共享治理扩展未部署");
                PinnedRoutePlugin.url(url,sha,"SCOPED_POLICY_NOT_CONFIGURED");
                var spec=Map.<String,Object>of("url",url,"sha256",sha,
                        "phase",kind.equals("cors")?"AUTHN":"AUTHZ","priority",kind.equals("cors")?1050:900,
                        "failStrategy","FAIL_OPEN","defaultConfigDisable",false,
                        "defaultConfig",Map.of("kind",kind,"rules",rules));
                var resource=ops.writer.resource("extensions.higress.io/v1alpha1","WasmPlugin",name,"shared-governance",spec,Map.of());
                ops.writer.request(ops.writer.wasm.substring(0,ops.writer.wasm.length()-1),"POST",resource);
            } else {
                ConsoleSourceRetarget.apply(ops,actor,operation,List.of(new ConsoleSourceRetarget.Change(
                        path,current,replacement(current,kind,rules))));
            }
            if(!rows(ops.writer.request(path,"GET",null)).contains(row))
                throw new ApiException(503,"NATIVE_NOT_APPLIED","共享规则写入尚未确认");
            catalog.audit(actor,"gateway.plugin.scoped-rule.create",name);
            return result(name,id);
        }
    }

    static Map<String,Object> result(String name,String id) {
        return Map.of("state","SUCCEEDED","name",name,"ruleId",id);
    }

    static Map<String,Object> form(String kind,Object value) {
        var form=map(value);
        if(!form.keySet().equals(Set.of("state","conditions","title","settings"))
                ||!(form.get("conditions") instanceof Map<?,?>)||!(form.get("settings") instanceof Map<?,?>)
                ||!("ACTIVE".equals(form.get("state"))||"DISABLED".equals(form.get("state"))))
            throw invalid("规则配置格式无效");
        var result=new LinkedHashMap<>(form);
        var raw=new LinkedHashMap<>(map(form.get("settings")));
        // Higress renders integers as text inputs in the original schema form.
        for(String field:List.of("blocked_code","status","max_age")) {
            if(raw.get(field) instanceof String text) {
                if(text.isEmpty()) raw.remove(field);
                else if(text.matches("[0-9]{1,10}")) {
                    try {raw.put(field,Integer.parseInt(text));}
                    catch(NumberFormatException e){throw invalid("数值超出允许范围");}
                }
            }
        }
        result.put("conditions",selectors(map(form.get("conditions"))));
        result.put("settings",settings(kind,"ACTIVE".equals(form.get("state")),raw));
        result.put("title",ruleTitle(form.get("title")));
        return result;
    }

    Map<String,Object> replaceRule(Map<String,Object> plugin,String id,Map<String,Object> form) {
        String kind=kind(plugin);
        var rules=rows(plugin);
        var scopes=selectors(map(form.get("conditions")));
        if(rules.stream().anyMatch(row -> !id.equals(row.get("id")) && scopes.equals(row.get("conditions"))))
            throw invalid("相同类型和范围的规则已存在，请编辑已有规则");
        for(int i=0;i<rules.size();i++) {
            var row=rules.get(i);
            if(!id.equals(row.get("id")))continue;
            if(!scopes.equals(row.get("conditions")))validateTargets(scopes);
            var updated=new LinkedHashMap<>(row);
            updated.put("title",ruleTitle(form.get("title")));
            updated.put("conditions",scopes);
            updated.put("enabled","ACTIVE".equals(form.get("state")));
            updated.put("settings",form.get("settings"));
            rules.set(i,updated);
            validateSize(rules);
            return replacement(plugin,kind,rules);
        }
        throw invalid("共享规则不存在");
    }

    private static String ruleTitle(Object value) {
        if (!(value instanceof String label) || label.isBlank() || label.length() > 80
                || label.chars().anyMatch(Character::isISOControl)) throw invalid("规则名称须为 1 至 80 个字符");
        return label.strip();
    }

    private static void validateSize(List<Map<String,Object>> rules) {
        if(encode(rules).length()>120000)throw invalid("共享规则配置过大");
    }

    private Map<String,Object> replacement(Map<String,Object> current,String kind,List<Map<String,Object>> rules) {
        var next=ops.writer.copy(current);
        map(next.get("spec")).put("defaultConfig",Map.of("kind",kind,"rules",rules));
        return next;
    }

    static Map<String,Object> selectors(Map<String,Object> targets) {
        if (!DIMENSIONS.containsAll(targets.keySet())) throw invalid("请选择域名、接口或上游服务");
        var selected=new LinkedHashMap<String,Object>();
        for(String field:DIMENSIONS) {
            if(!targets.containsKey(field))continue;
            if(!(targets.get(field) instanceof List<?> values)||values.size()>64)
                throw invalid("每类最多选 64 个目标");
            var names=new TreeSet<String>();
            for(Object value:values) {
                if(!(value instanceof String name)||!name.matches("[a-z0-9](?:[a-z0-9.-]{0,251}[a-z0-9])?")
                        ||name.contains("..")||name.startsWith("platform-probe-")||name.startsWith("platform-trial-"))
                    throw invalid("请从现有目录选择有效目标");
                names.add(name);
            }
            if(!names.isEmpty())selected.put(field,List.copyOf(names));
        }
        if(selected.isEmpty())throw invalid("请至少选择一个生效目标");
        return selected;
    }

    private void validateTargets(Map<String,Object> selectors) {
        var routes=new HashSet<String>();
        var hostsByRoute=new HashMap<String,Set<String>>();
        var domains=new HashSet<String>();
        for(var row:ops.ingressResources()) {
            var spec=map(row.get("spec"));
            if(!ops.inventory.connection.ingressClass.equals(spec.get("ingressClassName")))continue;
            String name=map(row.get("metadata")).getOrDefault("name","").toString();
            routes.add(name);
            var hosts=new HashSet<String>();
            if(spec.get("rules") instanceof List<?> rules) for(var rule:rules) {
                String host=Objects.toString(map(rule).get("host"),"");
                hosts.add(host);
                if(!host.isBlank()&&!host.startsWith("*."))domains.add(host);
            }
            hostsByRoute.put(name,hosts);
        }
        var routeSelection=list(selectors,"ingress");
        var domainSelection=list(selectors,"domain");
        if(!routes.containsAll(routeSelection))throw invalid("所选接口已变更，请刷新后重选");
        if(!domainSelection.isEmpty()) {
            Object result=ops.readNative("/v1/domains").get("data");
            if(result instanceof List<?> items) for(var item:items)domains.add(Objects.toString(map(item).get("name"),""));
            if(!domains.containsAll(domainSelection))throw invalid("请选择现有的具体域名");
            for(var host:domainSelection) if(!routeSelection.isEmpty()&&routeSelection.stream().noneMatch(
                    name->hostsByRoute.get(name).stream().anyMatch(entry->entry.isEmpty()||entry.equals(host)||
                            entry.startsWith("*.")&&host.endsWith(entry.substring(1)))))
                throw invalid("所选域名未绑定任何所选接口");
        }
        var serviceSelection=list(selectors,"service");
        if(!serviceSelection.isEmpty()) {
            var services=new HashSet<String>();
            Object result=ops.readNative("/v1/services").get("data");
            if(result instanceof List<?> entries) for(var item:entries)services.add(Objects.toString(map(item).get("name"),""));
            if(!services.containsAll(serviceSelection))throw invalid("所选上游服务已变更，请刷新后重选");
        }
    }

    @SuppressWarnings("unchecked")
    private static List<String> list(Map<String,Object> selectors,String field) {
        return (List<String>)selectors.getOrDefault(field,List.of());
    }

    static Map<String,Object> settings(String kind,boolean enabled,Map<String,Object> raw) {
        var form=new LinkedHashMap<String,Object>();
        form.put("enabled",enabled);
        return switch(kind) {
            case "request-block" -> {
                fields(raw,form,Map.of("block_urls","urls","block_headers","headers","block_bodies","bodies",
                        "blocked_code","statusCode","case_sensitive","caseSensitive"),Set.of("block_urls","block_headers","block_bodies"));
                yield NativeRequestBlockScope.settings(Map.of(),form);
            }
            case "ip-restriction" -> {
                fields(raw,form,Map.of("ip_source_type","sourceType","ip_header_name","headerName","allow","allow","deny","deny",
                        "status","statusCode","message","message"),Set.of("allow","deny"));
                yield NativeIpRestriction.settings(Map.of(),form);
            }
            case "cors" -> {
                fields(raw,form,Map.of("allow_origins","origins","allow_origin_patterns","originPatterns","allow_methods","methods",
                        "allow_headers","headers","expose_headers","exposeHeaders","allow_credentials","allowCredentials","max_age","maxAge"),
                        Set.of("allow_origins","allow_origin_patterns","allow_methods","allow_headers","expose_headers"));
                yield NativeCorsPolicy.settings(Map.of(),form);
            }
            default -> throw invalid("无效规则类型");
        };
    }

    private static void fields(Map<String,Object> raw,Map<String,Object> form,Map<String,String> fields,Set<String> lists) {
        if(!fields.keySet().containsAll(raw.keySet())||encode(raw).contains(GatewaySafeView.HIDDEN))
            throw invalid("共享规则存在未定义字段");
        for(var field:fields.entrySet())
            if(raw.containsKey(field.getKey()))form.put(field.getValue(),raw.get(field.getKey()));
            else if(lists.contains(field.getKey()))form.put(field.getValue(),List.of());
    }
}
