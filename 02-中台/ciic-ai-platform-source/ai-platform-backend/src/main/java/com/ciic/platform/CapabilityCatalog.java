package com.ciic.platform;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static com.ciic.platform.CapabilityModels.*;

/** Catalog, immutable release snapshots, governance and durable operation reservations. */
@Service
public final class CapabilityCatalog {
    @org.springframework.beans.factory.annotation.Value("${platform.native.grant-validity-plugin-url:}") String grantValidityPluginUrl="";
    @org.springframework.beans.factory.annotation.Value("${platform.native.existing-grant-validity-plugin-url:}") String existingGrantValidityPluginUrl="";
    @org.springframework.beans.factory.annotation.Value("${PLATFORM_MODEL_SCOPE_MIGRATION_GATEWAYS:}") String modelScopeMigrationGateways="";
    @org.springframework.beans.factory.annotation.Value("${platform.capability-native.rest-mcp-deployment-handoff-enabled:false}")
    boolean restMcpDeploymentHandoffEnabled;
    @org.springframework.beans.factory.annotation.Autowired GatewayInventory legacyMcpInventory;
    // Resolve lazily: the worker itself depends on this catalog and the native adapter.
    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.beans.factory.ObjectProvider<LegacyMcpProtectedReleaseWorker> protectedReleaseWorkers;
    final JdbcTemplate db;final KeyVault vault;final ResourceAccess access;final TransactionTemplate tx;
    static final String UPSTREAM_FIELDS = """
        u.id AS upstreamId,u.name,u.host,u.port,u.scheme,u.auth_mode AS authMode,u.version,
        u.encrypted_credential IS NOT NULL AS hasCredential,
        (SELECT k.phase FROM upstream_service_key_change k WHERE k.upstream_id=u.id) AS serviceKeyState,
        (SELECT k.error_code FROM upstream_service_key_change k WHERE k.upstream_id=u.id) AS serviceKeyIssue,
        EXISTS (SELECT 1 FROM upstream_retirement z WHERE z.upstream_id=u.id) AS archived,
        EXISTS (SELECT 1 FROM gateway_upstream_source link WHERE link.upstream_id=u.id AND link.native_service_name IS NOT NULL) AS discoveredService,
        EXISTS (SELECT 1 FROM gateway_upstream_source b WHERE b.upstream_id=u.id) AS gatewaySourceLinked,
        (SELECT b.ai_provider FROM gateway_upstream_source b WHERE b.upstream_id=u.id) AS aiProvider,
        (SELECT b.ai_address_mode FROM gateway_upstream_source b WHERE b.upstream_id=u.id) AS aiAddressMode,
        (SELECT b.ai_address_path FROM gateway_upstream_source b WHERE b.upstream_id=u.id) AS aiAddressPath
        """;

    CapabilityCatalog(JdbcTemplate db,KeyVault vault,ResourceAccess access,PlatformTransactionManager manager){this.db=db;this.vault=vault;this.access=access;tx=new TransactionTemplate(manager);}
    void active(String user){if(db.queryForObject("SELECT COUNT(*) FROM platform_user WHERE id=? AND status='ACTIVE'",Integer.class,user)==0)throw new ApiException(403,"FORBIDDEN","账户不可用");}
    Map<String,Object> revisionRow(String sql,Object... args){var rows=db.queryForList(sql,args);if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","能力版本不存在");return rows.getFirst();}
    Map<String,Object> owned(String actor,String id,boolean lock){
        active(actor);
        var rows=db.queryForList("SELECT * FROM capability WHERE id=?"+(lock?" FOR UPDATE":""),id);
        if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","能力不存在");var row=rows.getFirst();
        if(!actor.equals(row.get("owner_id"))&&!access.isAdmin(actor))throw new ApiException(404,"NOT_FOUND","能力不存在");return row;
    }
    void requireRevisionManaged(String cap){if(db.queryForObject("SELECT COUNT(*) FROM native_capability_business_identity WHERE capability_id=?",Integer.class,cap)>0)throw new ApiException(409,"NATIVE_RESOURCE_MANAGED_EXTERNALLY","此能力的配置由原生接口维护，不能创建独立的发布版本");}
    void expected(Map<String,Object> row,long version){if(((Number)row.get("version")).longValue()!=version)throw new ApiException(409,"VERSION_CONFLICT","资源版本已变化");}
    void idle(Map<String,Object> row){if(row.get("active_operation_id")!=null)throw new ApiException(409,"OPERATION_IN_PROGRESS","能力已有未完成操作");if("ARCHIVED".equals(row.get("status")))throw new ApiException(409,"CAPABILITY_ARCHIVED","能力已归档");}
    void audit(String actor,String action,String id){var origin=ConsoleAuditOrigin.current();db.update("INSERT INTO audit_event(id,actor_id,action,resource_id,operation_origin,origin_principal) VALUES(?,?,?,?,?,?)",KeyVault.id("audit"),actor,action,id,origin.source(),origin.principal());}
    String replay(String actor,String route,String idem,String digest){
        if(idem==null||!idem.matches("[A-Za-z0-9._:-]{1,128}"))throw new ApiException(422,"INVALID_IDEMPOTENCY_KEY","必须提供有效幂等标识");
        var rows=db.queryForList("SELECT request_digest,result_id FROM capability_command WHERE actor_id=? AND route_key=? AND idempotency_key=?",actor,route,idem);
        if(rows.isEmpty())return null;if(!digest.equals(rows.getFirst().get("request_digest")))throw new ApiException(409,"IDEMPOTENCY_CONFLICT","相同幂等标识对应不同请求");return (String)rows.getFirst().get("result_id");
    }
    void remember(String actor,String route,String idem,String digest,String id){db.update("INSERT INTO capability_command VALUES(?,?,?,?,?)",actor,route,idem,digest,id);}
    void actorLock(String actor){active(actor);db.queryForMap("SELECT id FROM platform_user WHERE id=? FOR UPDATE",actor);}
    public Map<String,Object> create(String actor,String name,Type type,Visibility visibility,String idem){
        if(name==null||name.isBlank()||name.length()>100||type==null||visibility==null)throw invalid("能力名称、类型和可见性必填");
        String digest=vault.fingerprint(encode(List.of(name,type,visibility)));
        return tx.execute(s->{actorLock(actor);String old=replay(actor,"capability.create",idem,digest);if(old!=null)return get(actor,old);String id=KeyVault.id("cap");db.update("INSERT INTO capability(id,owner_id,name,type,visibility) VALUES(?,?,?,?,?)",id,actor,name,type.name(),visibility.name());remember(actor,"capability.create",idem,digest,id);audit(actor,"capability.create",id);return get(actor,id);});
    }
    public Map<String,Object> get(String actor,String id){
        active(actor);var rows=db.queryForList("SELECT c.* FROM capability c WHERE c.id=? AND "+CapabilityVisibility.VISIBLE+"",id,actor);
        if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","能力不存在");var r=rows.getFirst();var out=new LinkedHashMap<String,Object>();
        for(var field:Map.of("capabilityId","id","ownerId","owner_id","name","name","type","type","visibility","visibility","status","status","healthState","health_state","activeRevisionId","active_revision_id","version","version","operationId","active_operation_id").entrySet())out.put(field.getKey(),r.get(field.getValue()));out.put("organizationIds",db.queryForList("SELECT organization_id FROM capability_visible_organization WHERE capability_id=? ORDER BY organization_id",String.class,id));return out;
    }
    public List<Map<String,Object>> list(String actor){active(actor);return db.queryForList("SELECT c.id FROM capability c WHERE "+CapabilityVisibility.VISIBLE+" AND NOT EXISTS (SELECT 1 FROM native_capability_business_identity n WHERE n.capability_id=c.id) ORDER BY c.created_at DESC,c.id DESC LIMIT 100",actor).stream().map(r->get(actor,(String)r.get("id"))).toList();}
    static void validateUpstream(UpstreamInput input){
        if(input==null||input.name()==null||input.name().isBlank()||input.name().length()>100||input.host()==null||input.host().length()>253||!input.host().matches("[A-Za-z0-9][A-Za-z0-9.-]*")||input.port()==null||input.port()<1||input.port()>65535||input.scheme()==null||!Set.of("HTTP","HTTPS").contains(input.scheme())||input.authMode()==null)throw invalid("上游名称、域名、端口、协议或鉴权模式无效");
        boolean fixed=input.authMode()==AuthMode.FIXED_UPSTREAM_CREDENTIAL;
        if(fixed&&(input.credential()==null||input.credential().isBlank()||input.credential().length()>4096||input.credential().chars().anyMatch(c->c<' '||c==127)))throw invalid("固定上游凭据必填且不能包含控制字符");
        if(input.credential()!=null&&input.authMode()==AuthMode.PASS_THROUGH)NativeServiceCredentials.bearerToken(input.credential());
        if(input.credential()!=null&&input.authMode()==AuthMode.GATEWAY_ONLY)throw invalid("仅平台鉴权不接受上游凭据");
    }
    public Map<String,Object> upstream(String actor,UpstreamInput input,String idem){
        validateUpstream(input);
        String digest=vault.fingerprint(encode(input));
        return tx.execute(s->{actorLock(actor);String old=replay(actor,"upstream.create",idem,digest);if(old!=null)return upstreamGet(actor,old);String id=KeyVault.id("upstream");db.update("INSERT INTO upstream(id,owner_id,name,host,port,scheme,auth_mode,encrypted_credential) VALUES(?,?,?,?,?,?,?,?)",id,actor,input.name(),input.host(),input.port(),input.scheme(),input.authMode().name(),input.credential()==null?null:vault.encrypt(input.credential(),id));remember(actor,"upstream.create",idem,digest,id);audit(actor,"upstream.create",id);return upstreamGet(actor,id);});
    }
    public Map<String,Object> upstreamGet(String actor,String id){active(actor);var rows=db.queryForList("SELECT "+UPSTREAM_FIELDS+" FROM upstream u WHERE u.id=? AND (u.owner_id=? OR ?=TRUE)",id,actor,access.isAdmin(actor));if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","上游不存在");return GatewaySourceRuntime.view(this,id,rows.getFirst());}
    Map<String,Object> capabilityUpstream(String actor,String cap,String id){
        owned(actor,cap,false);
        Map<String,Object> upstream;
        if(db.queryForObject("SELECT COUNT(*) FROM capability_upstream_permission WHERE capability_id=? AND upstream_id=?",Integer.class,cap,id)==0)upstream=upstreamGet(actor,id);
        else{
            var rows=db.queryForList("SELECT "+UPSTREAM_FIELDS+" FROM upstream u WHERE u.id=?",id);
            if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","上游不存在");
            upstream=GatewaySourceRuntime.view(this,id,rows.getFirst());
        }
        Object archived=upstream.get("archived");
        if(Boolean.TRUE.equals(archived)||archived instanceof Number n&&n.intValue()!=0)throw archivedUpstream();
        return upstream;
    }
    void lockSelectableUpstream(String id){
        if(db.queryForList("SELECT id FROM upstream WHERE id=? FOR UPDATE",id).isEmpty())throw new ApiException(404,"NOT_FOUND","上游不存在");
        if(!db.queryForList("SELECT upstream_id FROM upstream_retirement WHERE upstream_id=? FOR SHARE",id).isEmpty())throw archivedUpstream();
        if(!db.queryForList("SELECT id FROM upstream_service_key_change WHERE upstream_id=? AND phase IN ('INSTALLING','VERIFYING','REVERTING') FOR SHARE",id).isEmpty())
            throw new ApiException(409,"UPSTREAM_KEY_CHANGING","联调 Key 正在切换，请稍后再发布或准备此接入。");
    }
    private static ApiException archivedUpstream(){
        return new ApiException(409,"UPSTREAM_ARCHIVED","所选接入已归档，请恢复原接入或改用其他接入。");
    }
    public List<Map<String,Object>> upstreamList(String actor){active(actor);return db.queryForList("SELECT id FROM upstream WHERE (owner_id=? OR ?=TRUE) AND NOT EXISTS (SELECT 1 FROM upstream_retirement z WHERE z.upstream_id=upstream.id) ORDER BY created_at DESC,id DESC LIMIT 100",actor,access.isAdmin(actor)).stream().map(r->upstreamGet(actor,(String)r.get("id"))).toList();}
    public Map<String,Object> revision(String actor,String cap,String revision){owned(actor,cap,false);var rows=db.queryForList("SELECT id,number,state,version,snapshot_json,config_digest,review_state,publication_base FROM capability_revision WHERE id=? AND capability_id=?",revision,cap);if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","能力版本不存在");var r=rows.getFirst();var out=new LinkedHashMap<String,Object>();out.put("revisionId",r.get("id"));out.put("number",r.get("number"));out.put("state",r.get("state"));out.put("version",r.get("version"));out.put("configurationDigest",r.get("config_digest"));out.put("reviewState",r.get("review_state"));out.put("publicationBase",r.get("publication_base"));out.put("configuration",decode((String)r.get("snapshot_json")));return out;}
    public List<Map<String,Object>> revisions(String actor,String cap){owned(actor,cap,false);return db.queryForList("SELECT id FROM capability_revision WHERE capability_id=? ORDER BY number DESC LIMIT 100",cap).stream().map(r->revision(actor,cap,(String)r.get("id"))).toList();}
    Snapshot build(String actor,String cap,List<InterfaceInput> inputs){
        validate(inputs);
        var prior = new HashMap<String, Interface>();
        for (String json : db.queryForList("SELECT snapshot_json FROM capability_revision WHERE capability_id=? AND state='RELEASED' ORDER BY number DESC",
                 String.class, cap)) {
            for (var iface : decode(json).interfaces()) prior.putIfAbsent(iface.key(), iface);
        }
        var interfaces = new ArrayList<Interface>();
        for (var input : inputs) {
            var old = prior.get(input.key());
            var operation = input.operation();
            if (input.protocol().selectsModel() && operation == null
                    && (input.protocol().fixedContract() || old == null || old.operation() != null))
                operation = OperationScope.model(input);
            if (old != null && old.protocol() != input.protocol()
                    && (old.protocol().fixedContract() || input.protocol().fixedContract()
                        || LegacyMcpRevision.isLegacy(old.protocol()) || LegacyMcpRevision.isLegacy(input.protocol())))
                throw new ApiException(409,"INTERFACE_PROTOCOL_CONFLICT","已经发布的接口使用固定协议。发布其他协议时请新增接口");
            if (operation != null) {
                operation.validate(input.protocol(), input.probe());
                if (operation.hasSelector() && input.messageTransform()!=null && input.messageTransform().requestRules()!=null) {
                    String field=operation.jsonField();
                    if(input.messageTransform().requestRules().stream().anyMatch(rule -> rule.target()==TransformTarget.BODY &&
                            (field.equals(rule.key()) || field.equals(rule.newKey()))))
                        throw invalid("model".equals(field) && input.protocol()==CapturePlans.Protocol.MODEL && input.aiRouting()==null
                            ? "请求转换不能修改授权使用的 model。请到「接口与上游」填写上游模型名"
                            : "请求转换不能修改授权范围使用的字段 " + field);
                }
                if (input.aiRouting() != null && !operation.jsonValue().equals(input.aiRouting().logicalModel()))
                    throw invalid("对外模型名必须与模型部署池的调用模型一致");
            }
            UpstreamModelNative.validate(input, operation);
            String nativeAiProvider=null;
            if (input.aiRouting() == null) {
                var upstream=capabilityUpstream(actor,cap,input.upstreamId());
                NativeAiProviderAccess.validateTarget(upstream,input.protocol(),input.upstreamPath());
                for(var id:restUpstreamIds(input.upstreamId(),input.restMcp())){
                    if(!input.upstreamId().equals(id))
                        NativeAiProviderAccess.validateTarget(capabilityUpstream(actor,cap,id),input.protocol(),null);
                }
                if(upstream.get("aiProvider")!=null){
                    nativeAiProvider=upstream.get("aiProvider").toString();
                    MarketNativeAiRoute.exactPath(input.path());
                    if(input.pathRewrite()!=null)
                        throw invalid("使用 AI 服务时，请在「接口与上游」中配置上游路径，不要重复添加路径改写规则");
                    if(!input.protocol().isRerank()&&"BASE_URL".equals(upstream.get("aiAddressMode"))&&!input.path().endsWith(input.protocol().path))
                        throw invalid("使用 AI 提供者 Base URL 时，对外路径须以 "+input.protocol().path+" 结尾");
                }
            } else validateAiUpstreams(actor,cap,input.aiRouting());
            var nativeModelTargets=NativeModelSplit.validate(input,operation,nativeAiProvider);
            var rows = db.queryForList("SELECT id FROM interface_definition WHERE capability_id=? AND stable_key=?",cap,input.key());
            String id;
            if (rows.isEmpty()) {
                id=KeyVault.id("interface");
                db.update("INSERT INTO interface_definition VALUES(?,?,?)",id,cap,input.key());
            } else id = (String) rows.getFirst().get("id");
            if (input.trafficLimits()!=null && input.trafficLimits().applicationOverrides()!=null) {
                for (String app : input.trafficLimits().applicationOverrides().keySet()) {
                    if (db.queryForObject("SELECT COUNT(*) FROM capability_grant WHERE capability_id=? AND app_id=? AND state IN ('ACTIVE','APPLYING','REQUESTED') AND JSON_CONTAINS(scope_json,JSON_QUOTE(?))",
                            Integer.class,cap,app,id)==0)
                        throw invalid("应用差异限额只允许本接口已授权或待审批的应用");
                }
            }
            var next = new Interface(id,input.key(),input.path(),input.protocol(),input.upstreamId(),input.upstreamPath(),
                LegacyMcpRevision.isLegacy(input.protocol())?LegacyMcpRevision.probeMarker()
                    :input.restMcp()==null?input.probe():McpRestNative.probeDefinition(),input.aiRouting(),input.cors(),input.trafficLimits(),
                input.responseCache(),input.tokenQuota(),input.requestValidation(),input.ipAccess(),input.requestBlocking(),
                input.messageTransform(),input.trafficTag(),input.errorResponse(),input.staticResponse(),input.mcpMetadata(),
                input.restMcp(),input.localRateLimit(),input.dataMasking(),input.pathRewrite(),operation,input.chatThinking(),input.upstreamModel(),nativeAiProvider,nativeModelTargets);
            if (old != null && !Objects.equals(old.operation(), operation) && !ModelScopeMigration.narrows(old, next))
                throw new ApiException(409,"INTERFACE_SCOPE_CONFLICT","此接口已有发布记录。更改授权范围时请使用新的接口标识，让应用重新申请");
            interfaces.add(next);
        }
        OperationClaims.distinct(interfaces);
        interfaces.sort(Comparator.comparing(Interface::key));
        return new Snapshot(List.copyOf(interfaces));
    }
    private void requireModelOperations(String cap,Snapshot snapshot){
        var unscoped=snapshot.interfaces().stream().filter(i->i.protocol()==CapturePlans.Protocol.MODEL&&i.operation()==null).toList();
        if(unscoped.isEmpty())return;
        var previouslyPublished=new HashSet<String>();
        var alreadyScoped = new HashSet<String>();
        for(String stored:db.queryForList("SELECT snapshot_json FROM capability_revision WHERE capability_id=? AND state='RELEASED'",String.class,cap))
            for (var entry : decode(stored).interfaces()) {
                if (entry.protocol() != CapturePlans.Protocol.MODEL) continue;
                (entry.operation() == null ? previouslyPublished : alreadyScoped).add(entry.interfaceId());
            }
        if (unscoped.stream().anyMatch(i -> alreadyScoped.contains(i.interfaceId())))
            throw new ApiException(409,"INTERFACE_SCOPE_CONFLICT","已按模型授权的接口不能恢复为整路径授权");
        if(unscoped.stream().anyMatch(i->!previouslyPublished.contains(i.interfaceId())))
            throw invalid("请重新保存草稿并确认对外模型名，再发布模型接口");
    }
    void validateAiUpstreams(String actor,String cap,AiRouting pool){
        if(!"MODEL".equals(owned(actor,cap,false).get("type")))throw invalid("只有MODEL能力可以声明AI部署池");
        String scheme=null;
        for(var d:pool.deployments()){
            var u=capabilityUpstream(actor,cap,d.upstreamId());
            Object discovered=u.get("discoveredService");
            if(Boolean.TRUE.equals(discovered)||discovered instanceof Number n&&n.intValue()!=0)
                throw new ApiException(422,"AI_POOL_SOURCE_UNSUPPORTED","模型部署池请选择固定地址或域名的服务");
            if(scheme!=null&&!scheme.equals(u.get("scheme")))throw invalid("首期部署池不能混用HTTP和HTTPS上游");
            scheme=(String)u.get("scheme");
            if(!"FIXED_UPSTREAM_CREDENTIAL".equals(u.get("authMode")))throw invalid("首期AI部署池需要独立固定Bearer上游凭据");
            String credential=vault.decrypt(db.queryForObject("SELECT encrypted_credential FROM upstream WHERE id=?",String.class,d.upstreamId()),d.upstreamId());
            if(!credential.startsWith("Bearer ")||credential.length()<=7||credential.substring(7).chars().anyMatch(Character::isWhitespace))throw invalid("AI部署池上游凭据必须为Bearer加非空Token");
        }
    }
    private static String publicationBase(Map<String,Object> capability){
        return Objects.toString(capability.get("active_revision_id"), "");
    }
    // Called with the capability row locked, so a publication cannot change between the check and write.
    private void requirePublicationBase(String cap,Map<String,Object> capability,Object base){
        String active=publicationBase(capability);
        if(base!=null&&active.equals(base))return;
        if(base==null&&active.isEmpty()&&db.queryForList(
                "SELECT id FROM capability_revision WHERE capability_id=? AND state='RELEASED' LIMIT 1",String.class,cap).isEmpty())return;
        throw new ApiException(409,"REVISION_BASE_CONFLICT","无法确认草稿基于当前生效版本。请读取最新配置并重新创建草稿。");
    }
    public Map<String,Object> createRevision(String actor,String cap,long version,String idem,List<InterfaceInput> inputs){
        validate(inputs);String digest=vault.fingerprint(encode(inputs));return tx.execute(s->{var c=owned(actor,cap,true);requireRevisionManaged(cap);String route="revision.create:"+cap,old=replay(actor,route,idem,digest);if(old!=null)return revision(actor,cap,old);expected(c,version);idle(c);var snapshot=build(actor,cap,inputs);long number=db.queryForObject("SELECT COALESCE(MAX(number),0)+1 FROM capability_revision WHERE capability_id=?",Long.class,cap);String id=KeyVault.id("revision");db.update("INSERT INTO capability_revision(id,capability_id,number,snapshot_json,publication_base) VALUES(?,?,?,?,?)",id,cap,number,encode(snapshot),publicationBase(c));ConsoleRouteOptions.inherit(this,(String)c.get("active_revision_id"),id,snapshot);db.update("UPDATE capability SET version=version+1 WHERE id=?",cap);remember(actor,route,idem,digest,id);audit(actor,"capability.revision.create",id);return revision(actor,cap,id);});
    }
    public Map<String,Object> updateRevision(String actor,String cap,String id,long version,List<InterfaceInput> inputs){validate(inputs);return tx.execute(s->{var c=owned(actor,cap,true);idle(c);var r=revisionRow("SELECT state,version,publication_base FROM capability_revision WHERE id=? AND capability_id=? FOR UPDATE",id,cap);expected(r,version);if(!"DRAFT".equals(r.get("state")))throw new ApiException(409,"REVISION_FROZEN","版本已经冻结，不可原地修改");requirePublicationBase(cap,c,r.get("publication_base"));var snapshot=build(actor,cap,inputs);for(var i:snapshot.interfaces())if(McpRestNative.perToolPaths(i.restMcp()))ConsoleRouteOptions.validateRestMcpRewrite(i.restMcp(),ConsoleRouteOptions.get(this,id,i.interfaceId()));db.update("UPDATE capability_revision SET snapshot_json=?,version=version+1 WHERE id=?",encode(snapshot),id);audit(actor,"capability.revision.update",id);return revision(actor,cap,id);});}
    public Map<String,Object> validateRevision(String actor,String cap,String id,long version){
        return tx.execute(s->{
            var c=owned(actor,cap,true);idle(c);
            var r=revisionRow("SELECT state,version,snapshot_json,publication_base FROM capability_revision WHERE id=? AND capability_id=? FOR UPDATE",id,cap);
            expected(r,version);
            if(!"DRAFT".equals(r.get("state")))throw new ApiException(409,"REVISION_FROZEN","只能冻结草稿");
            requirePublicationBase(cap,c,r.get("publication_base"));
            var snapshot=decode((String)r.get("snapshot_json"));
            for(var i:snapshot.interfaces())for(String upstream:upstreamIds(i))capabilityUpstream(actor,cap,upstream);
            requireModelOperations(cap,snapshot);
            var legacy=new LegacyMcpRevision(this).freeze(snapshot);
            new OperationClaims(this).check(cap,LegacyMcpRevision.exact(snapshot),legacy.mounts(),false);
            db.update("UPDATE capability_revision SET state='READY',config_digest=?,legacy_mcp_intent=?,version=version+1 WHERE id=?",
                legacy.digest(vault,snapshot),legacy.seal(vault,id),id);
            audit(actor,"capability.revision.freeze",id);
            return revision(actor,cap,id);
        });
    }
    public Map<String,Object> reviewRequest(String actor,String cap,String id,long version){
        return tx.execute(s->{
            var c=owned(actor,cap,true);idle(c);
            var r=revisionRow("SELECT state,version,review_state,snapshot_json,legacy_mcp_intent,config_digest FROM capability_revision WHERE id=? AND capability_id=? FOR UPDATE",id,cap);
            expected(r,version);
            if(!"READY".equals(r.get("state")))throw new ApiException(409,"REVISION_NOT_READY","需先冻结校验版本");
            new LegacyMcpRevision(this).verifyIfConfigured(id,r);
            db.update("UPDATE capability_revision SET review_state='PENDING',version=version+1 WHERE id=?",id);
            audit(actor,"capability.review.request",id);
            return revision(actor,cap,id);
        });
    }
    public Map<String,Object> review(String actor,String cap,String id,long version,boolean approved){
        if(!access.isAdmin(actor))throw new ApiException(403,"FORBIDDEN","首次发布审核需平台管理员");
        return tx.execute(s->{
            owned(actor,cap,true);
            var r=revisionRow("SELECT state,version,review_state,snapshot_json,legacy_mcp_intent,config_digest FROM capability_revision WHERE id=? AND capability_id=? FOR UPDATE",id,cap);
            expected(r,version);
            if(!"PENDING".equals(r.get("review_state"))||!"READY".equals(r.get("state")))throw new ApiException(409,"REVIEW_NOT_PENDING","版本没有待处理审核");
            if(approved)new LegacyMcpRevision(this).verifyIfConfigured(id,r);
            db.update("UPDATE capability_revision SET review_state=?,version=version+1 WHERE id=?",approved?"APPROVED":"REJECTED",id);
            audit(actor,approved?"capability.review.approve":"capability.review.reject",id);
            return revision(actor,cap,id);
        });
    }
    public Map<String,Object> impact(String actor,String cap){owned(actor,cap,false);return Map.of("capabilityId",cap,"activeGrants",db.queryForObject("SELECT COUNT(*) FROM capability_grant WHERE capability_id=? AND state='ACTIVE'",Integer.class,cap),"inFlightRequestsKnown",false);}
    public Map<String,Object> release(String actor,String cap,String revision,long version,String idem,boolean ack,boolean unpublish){
        if(!ack)throw new ApiException(422,"IMPACT_ACK_REQUIRED","必须确认调用影响");
        String digest=vault.fingerprint(encode(Arrays.asList(revision,unpublish,ack)));
        var result=reserveRelease(actor,cap,revision,version,idem,unpublish,digest,null,null);
        if(result.pending()==null)return result.operation();
        var pending=result.pending();
        var worker=protectedReleaseWorkers.getIfAvailable();
        if(worker==null)throw LegacyMcpProtectedReleaseBinding.conflict();
        var binding=worker.attest(pending);
        return reserveRelease(actor,cap,revision,version,idem,unpublish,digest,
            pending.forJob(binding.job().jobId()),binding).operation();
    }
    private record ReleaseReservation(Map<String,Object> operation,LegacyMcpRevision.ReleaseInputs pending) {}

    private ReleaseReservation reserveRelease(String actor,String cap,String revision,long version,String idem,boolean unpublish,
                                                String digest,LegacyMcpRevision.ReleaseInputs attested,
                                                LegacyMcpProtectedReleaseBinding binding) {
        return tx.execute(s->{var c=owned(actor,cap,true);requireRevisionManaged(cap);String route=(unpublish?"unpublish:":"release:")+cap,old=replay(actor,route,idem,digest);if(old!=null)return new ReleaseReservation(operation(actor,old),null);expected(c,version);idle(c);String target=revision;
            // An old SSE mount cannot be removed or replaced by the exact-path executor.
            var activeSnapshot=new Snapshot(List.of());
            if(c.get("active_revision_id") instanceof String activeRevision){
                activeSnapshot=decode(db.queryForObject(
                    "SELECT snapshot_json FROM capability_revision WHERE id=? AND capability_id=?",String.class,activeRevision,cap));
                LegacyMcpRevision.requireExactWorkerCompatible(activeSnapshot);
            }
            boolean modelScopeMigration=false;
            boolean callGuideOnly=false;
            boolean aggregateHandoff=false;
            if(unpublish){
                target=(String)c.get("active_revision_id");
                if(target==null||!"PUBLISHED".equals(c.get("status")))throw new ApiException(409,"NOT_PUBLISHED","能力未发布");
                aggregateHandoff=activeSnapshot.interfaces().stream().anyMatch(McpRestNative::multipleSources);
                if(aggregateHandoff)RestMcpReleaseHandoff.requireCommittedGrantAdmission(db,cap,target,activeSnapshot);
                for(var iface:activeSnapshot.interfaces())if(iface.restMcp()!=null){
                    if(legacyMcpInventory==null)throw new ApiException(503,"NATIVE_ADAPTER_UNAVAILABLE","暂时无法读取网关连接配置");
                    legacyMcpInventory.connection.restMcpRoutes.requireRetirementWitness();
                    RestMcpRouteWitness.requireRetirementScope(ConsoleRouteOptions.get(this,target,iface.interfaceId()));
                }
            }
            else {
                var r=revision(actor,cap,revision);
                if(!Set.of("READY","RELEASED").contains((String)r.get("state")))throw new ApiException(409,"REVISION_NOT_READY","版本未冻结");
                // Selecting a previously released revision is an explicit rollback, not a draft publish.
                if(!"RELEASED".equals(r.get("state")))requirePublicationBase(cap,c,r.get("publicationBase"));
                if(!Boolean.TRUE.equals(c.get("first_review_approved"))&&!Objects.equals(c.get("first_review_approved"),1)&&!"APPROVED".equals(r.get("reviewState")))throw new ApiException(409,"FIRST_REVIEW_REQUIRED","首次发布需审核冻结版本");
                var snapshot=(Snapshot)r.get("configuration");
                if(LegacyMcpRevision.hasLegacy(snapshot)) {
                    // No replacement/rollback is admitted into this first-release worker.
                    if(c.get("active_revision_id")!=null || !"DRAFT".equals(c.get("status")) || !"READY".equals(r.get("state"))
                        || protectedReleaseWorkers==null || protectedReleaseWorkers.getIfAvailable()==null)
                        LegacyMcpRevision.requireExactWorkerCompatible(snapshot);
                    if(binding==null) {
                        var job=LegacyMcpProtectedReleaseAdmission.job(KeyVault.id("release"),cap,revision,null);
                        var inputs=new LegacyMcpRevision(this).releaseInputs(job);
                        return new ReleaseReservation(null,inputs);
                    }
                    if(!cap.equals(binding.job().capabilityId()) || !revision.equals(binding.job().revisionId())
                        || binding.job().previousRevisionId()!=null)throw LegacyMcpProtectedReleaseBinding.conflict();
                    String job=binding.job().jobId();
                    new LegacyMcpProtectedReleaseAdmission(this).reserveAttested(actor,attested,binding);
                    db.update("UPDATE capability SET status='PUBLISHING',active_operation_id=?,version=version+1 WHERE id=?",job,cap);
                    db.update("UPDATE capability_revision SET state='RELEASING' WHERE id=? AND capability_id=?",revision,cap);
                    remember(actor,route,idem,digest,job);
                    audit(actor,"capability.release.reserve",cap);
                    return new ReleaseReservation(operation(actor,job),null);
                }
                // A request revalidated after observation must never fall through to ordinary publication.
                if(binding!=null)throw LegacyMcpProtectedReleaseBinding.conflict();
                // A path-mode change on the active entrance cannot succeed by being retried.
                // Reject it before reserving the task or changing either revision's state.
                aggregateHandoff=restMcpDeploymentHandoffEnabled&&snapshot.interfaces().stream().anyMatch(McpRestNative::multipleSources);
                if(aggregateHandoff)McpRestNative.requireStablePathMode(activeSnapshot,snapshot);
                else McpRestNative.requireSafeSequentialPublication(activeSnapshot,snapshot);
                snapshot.interfaces().stream().flatMap(i->upstreamIds(i).stream()).distinct().sorted().forEach(this::lockSelectableUpstream);
                requireModelOperations(cap,snapshot);
                modelScopeMigration=ModelScopeMigration.checkRelease(this,c,revision,snapshot);
                if (modelScopeMigration) ModelScopeMigration.replicas(modelScopeMigrationGateways);
                new OperationClaims(this).check(cap,snapshot,true);
                if(aggregateHandoff&&modelScopeMigration)throw RestMcpReleaseHandoff.unsupported();
                callGuideOnly=!aggregateHandoff&&!modelScopeMigration && CallGuidePublication.eligible(this,c,revision,snapshot);
                if(!callGuideOnly)for(var iface:snapshot.interfaces())
                    if(NativeAiProviderAccess.strict(this,iface.upstreamId()))
                        NativeAiProviderAccess.probeKey(this,iface.upstreamId());
            }
            String job=KeyVault.id("release");
            var previousRevision=c.get("active_revision_id");
            String compatibleTrials=modelScopeMigration?ModelScopeMigration.compatibleTrialRevisions(this,cap,previousRevision):null;
            db.update("INSERT INTO capability_job(id,capability_id,actor_id,kind,revision_id,previous_revision_id,model_scope_migration,compatible_trial_revisions,phase,execution_profile) VALUES(?,?,?,?,?,?,?,?,?,?)",
                    job,cap,actor,unpublish?"UNPUBLISH":"RELEASE",target,previousRevision,modelScopeMigration,compatibleTrials,
                    callGuideOnly ? CallGuidePublication.PHASE : "PREPARE", aggregateHandoff?RestMcpReleaseHandoff.PROFILE:"ORDINARY");
            String status=unpublish?"UNPUBLISHING":modelScopeMigration||callGuideOnly?"PUBLISHED":"PUBLISHING";
            db.update("UPDATE capability SET status=?,active_operation_id=?,version=version+1 WHERE id=?",status,job,cap);
            if(!unpublish)db.update("UPDATE capability_revision SET state='RELEASING' WHERE id=?",target);
            remember(actor,route,idem,digest,job);audit(actor,unpublish?"capability.unpublish.reserve":"capability.release.reserve",cap);return new ReleaseReservation(operation(actor,job),null);});
    }
    public Map<String,Object> operation(String actor,String job){
        var rows=db.queryForList("SELECT * FROM capability_job WHERE id=?",job);
        if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","操作不存在");
        var row=rows.getFirst();
        owned(actor,(String)row.get("capability_id"),false);
        var result=new LinkedHashMap<String,Object>();
        result.put("operationId",job);
        result.put("capabilityId",row.get("capability_id"));
        result.put("revisionId",row.get("revision_id"));
        result.put("kind",row.get("kind"));
        result.put("state",row.get("state"));
        result.put("phase",row.get("phase"));
        result.put("attempts",row.get("attempts"));
        result.put("errorCode",row.get("error_code"));
        return result;
    }
    public Map<String,Object> requestUsage(String actor,String cap,String app,List<String> scope,String idem){return requestUsage(actor,cap,app,scope,idem,null,null);}
    public Map<String,Object> requestUsage(String actor,String cap,String app,List<String> scope,String idem,java.time.Instant validFrom,java.time.Instant expiresAt){
        access.requireMemberManagement(actor,app);get(actor,cap);
        GrantValidity.validate(validFrom,expiresAt);
        if(scope==null||scope.isEmpty()||scope.size()>16||new HashSet<>(scope).size()!=scope.size())throw invalid("必须明确选择接口，不能使用通配范围");
        var sorted=scope.stream().sorted().toList();String digest=vault.fingerprint(encode(validFrom==null&&expiresAt==null?List.of(app,sorted):Arrays.asList(app,sorted,validFrom,expiresAt)));
        return tx.execute(s->{actorLock(actor);String route="grant.request:"+cap,old=replay(actor,route,idem,digest);if(old!=null)return grant(actor,old);
            var c=db.queryForMap("SELECT * FROM capability WHERE id=? FOR UPDATE",cap);if(!"PUBLISHED".equals(c.get("status")))throw new ApiException(409,"NOT_PUBLISHED","只能申请已发布能力");
            String revision=(String)c.get("active_revision_id");
            var active=activeGrantRevision(cap,revision);
            var snapshot=decode((String)active.get("snapshot_json"));
            boolean committed=usesCommittedGrants(cap,revision,active,snapshot);
            if((validFrom!=null||expiresAt!=null)&&!committed&&grantValidityPluginUrl.isBlank())throw new ApiException(503,"GRANT_ARTIFACT_UNCONFIGURED","授权期限扩展尚未配置，不能申请有期限的授权");
            var available=snapshot.interfaces().stream().map(Interface::interfaceId).toList();
            if(!available.containsAll(scope))throw invalid("申请范围必须属于当前发布版本");String id=KeyVault.id("grant");db.update("INSERT INTO capability_grant(id,app_id,capability_id,scope_json,valid_from,expires_at) VALUES(?,?,?,?,?,?)",id,app,cap,encode(sorted),GrantValidity.sql(validFrom),GrantValidity.sql(expiresAt));remember(actor,route,idem,digest,id);audit(actor,"capability.usage.request",id);return grant(actor,id);});
    }
    public Map<String,Object> grant(String actor,String id){active(actor);var rows=db.queryForList("SELECT g.*,"+ProductResources.USAGE_REJECTION_REASON+" FROM capability_grant g WHERE g.id=?",id);if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","授权不存在");var r=rows.getFirst();boolean owner=access.isAdmin(actor)||db.queryForObject("SELECT COUNT(*) FROM capability WHERE id=? AND owner_id=?",Integer.class,r.get("capability_id"),actor)>0;if(!owner)access.requireView(actor,(String)r.get("app_id"));var out=new LinkedHashMap<String,Object>();out.put("grantId",id);out.put("applicationId",r.get("app_id"));out.put("capabilityId",r.get("capability_id"));out.put("interfaceIds",tools.jackson.databind.json.JsonMapper.builder().build().readValue((String)r.get("scope_json"),List.class));out.put("state",r.get("state"));if(r.get("rejectionReason")!=null)out.put("rejectionReason",r.get("rejectionReason"));var from=GrantValidity.instant(r.get("valid_from"));var until=GrantValidity.instant(r.get("expires_at"));var now=java.time.Instant.now();out.put("validFrom",from==null?null:from.toString());out.put("expiresAt",until==null?null:until.toString());out.put("validityState",GrantValidity.state(r,now));out.put("evaluatedAt",now.toString());return out;}
    public Map<String,Object> grantDecision(String actor,String id,long version,String idem,boolean approve,boolean revoke){return tx.execute(s->{var rows=db.queryForList("SELECT * FROM capability_grant WHERE id=? FOR UPDATE",id);if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","授权不存在");var g=rows.getFirst();String cap=(String)g.get("capability_id");var c=owned(actor,cap,true);String route=(revoke?"grant.revoke:":"grant.approve:")+id,digest=vault.fingerprint(encode(List.of(approve,revoke)));String replay=replay(actor,route,idem,digest);if(replay!=null)return operation(actor,replay);expected(c,version);idle(c);if(!"PUBLISHED".equals(c.get("status")))throw new ApiException(409,"NOT_PUBLISHED","授权变更需能力已发布");
        if(!Objects.equals(g.get("state"),revoke?"ACTIVE":"REQUESTED"))throw new ApiException(409,"GRANT_STATE_CONFLICT","授权状态不支持该操作");
        if(!approve&&!revoke){db.update("UPDATE capability_grant SET state='REJECTED' WHERE id=?",id);audit(actor,"capability.usage.reject",id);return grant(actor,id);}
        String revision=(String)c.get("active_revision_id");
        var active=activeGrantRevision(cap,revision);
        var snapshot=decode((String)active.get("snapshot_json"));
        if(!revoke){var available=snapshot.interfaces().stream().map(Interface::interfaceId).toList();var requested=tools.jackson.databind.json.JsonMapper.builder().build().readValue((String)g.get("scope_json"),List.class);if(!available.containsAll(requested))throw new ApiException(409,"GRANT_SCOPE_CONFLICT","申请范围已不属于当前发布版本");}
        if(usesCommittedGrants(cap,revision,active,snapshot)) {
            // The owner authorizes against committed SQL on every new operation. There is no
            // gateway write or consumer to update, so publish the grant and its terminal receipt atomically.
            String job=KeyVault.id("release");
            db.update("UPDATE capability_grant SET state=? WHERE id=?",revoke?"REVOKED":"ACTIVE",id);
            db.update("""
                INSERT INTO capability_job(id,capability_id,actor_id,kind,revision_id,previous_revision_id,state,phase)
                VALUES(?,?,?,?,?,?,'SUCCEEDED','COMPLETE')
                """,job,cap,actor,revoke?"REVOKE":"GRANT",revision,revision);
            db.update("UPDATE capability SET version=version+1 WHERE id=?",cap);
            remember(actor,route,idem,digest,job);
            audit(actor,revoke?"capability.grant.revoke.complete":"capability.grant.approve.complete",id);
            return operation(actor,job);
        }
        String job=KeyVault.id("release");db.update("UPDATE capability_grant SET state=? WHERE id=?",revoke?"REVOKING":"APPLYING",id);db.update("INSERT INTO capability_job(id,capability_id,actor_id,kind,revision_id,previous_revision_id,encrypted_context) VALUES(?,?,?,?,?,?,?)",job,cap,actor,revoke?"REVOKE":"GRANT",c.get("active_revision_id"),c.get("active_revision_id"),vault.encrypt(encode(Map.of("probeKey",vault.generate(),"grantId",id)),job));db.update("UPDATE capability SET active_operation_id=?,version=version+1 WHERE id=?",job,cap);remember(actor,route,idem,digest,job);audit(actor,revoke?"capability.grant.revoke.reserve":"capability.grant.approve.reserve",id);return operation(actor,job);});}
    private Map<String,Object> activeGrantRevision(String cap,String revision) {
        return revisionRow("""
            SELECT state,snapshot_json,legacy_mcp_intent,config_digest FROM capability_revision WHERE id=? AND capability_id=?
            """,revision,cap);
    }

    private boolean usesCommittedGrants(String cap,String revision,Map<String,Object> active,Snapshot snapshot) {
        if (snapshot.interfaces().stream().anyMatch(McpRestNative::multipleSources)) {
            RestMcpReleaseHandoff.requireCommittedGrantAdmission(db,cap,revision,snapshot);
            return true;
        }
        return usesCommittedLegacyGrants(cap,revision,active,snapshot);
    }

    /** Do not dispatch legacy snapshots to the exact-route worker or trust a staged/historical legacy revision. */
    private boolean usesCommittedLegacyGrants(String cap,String revision,Map<String,Object> active,Snapshot snapshot) {
        if(!LegacyMcpRevision.hasLegacy(snapshot))return false;
        if(snapshot.interfaces().size()!=1 || !"RELEASED".equals(active.get("state")))throw LegacyMcpRevision.incompatible();
        var intent=new LegacyMcpRevision(this).open(revision,snapshot,active);
        String mount=intent.mounts().getFirst().publicPrefix();
        if(!Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM capability_job j
              JOIN capability_mcp_mount_claim m ON m.capability_id=j.capability_id AND m.path=?
              WHERE j.capability_id=? AND j.revision_id=? AND j.kind='RELEASE' AND j.execution_profile=?
                AND j.state='SUCCEEDED' AND j.phase='COMPLETE' AND j.legacy_mcp_protected_binding IS NOT NULL)
            """,Boolean.class,mount,cap,revision,LegacyMcpProtectedReleaseAdmission.PROFILE)))throw LegacyMcpRevision.incompatible();
        return true;
    }

    public Map<String,Object> cancel(String actor,String job,long version,String idem) {
        return tx.execute(s->{
            var rows=db.queryForList("SELECT * FROM capability_job WHERE id=? FOR UPDATE",job);
            if(rows.isEmpty()) throw new ApiException(404,"NOT_FOUND","操作不存在");
            var j=rows.getFirst();
            var c=owned(actor,(String)j.get("capability_id"),true);
            String route="operation.cancel:"+job,digest=vault.fingerprint(job);
            String old=replay(actor,route,idem,digest);
            if(old!=null) return operation(actor,old);
            expected(c,version);
            if(!job.equals(c.get("active_operation_id")) || Set.of("SUCCEEDED","CANCELLED").contains((String)j.get("state")))
                throw new ApiException(409,"OPERATION_FINISHED","操作已结束");
            if(db.queryForObject("SELECT COUNT(*) FROM capability_job WHERE id=? AND lease_until>CURRENT_TIMESTAMP(6)",Integer.class,job)>0)
                throw new ApiException(409,"EXECUTOR_BUSY","执行中，请稍后恢复");
            if(RestMcpAggregateRetirement.matches(j) && db.queryForObject(
                "SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",Integer.class,job)>0)
                throw new ApiException(409,"REST_MCP_RETIREMENT_STARTED","网关已开始撤下入口，不能取消。请先完成下架；如需恢复服务，可重新发布该版本。");
            db.update("UPDATE capability_job SET state='ROLLBACK_REQUESTED',next_run_at=CURRENT_TIMESTAMP(6),lease_token=NULL,lease_until=NULL WHERE id=?",job);
            if(RestMcpReleaseHandoff.PROFILE.equals(j.get("execution_profile")) && "RELEASE".equals(j.get("kind"))) {
                db.update("DELETE FROM capability_rest_mcp_deployment_verified WHERE job_id=?",job);
                db.update("DELETE FROM capability_rest_mcp_deployment_request WHERE job_id=?",job);
            }
            remember(actor,route,idem,digest,job);
            audit(actor,"capability.operation.restore.request",job);
            if(LegacyMcpProtectedReleaseAdmission.PROFILE.equals(j.get("execution_profile")))
                new LegacyMcpProtectedCancellation(this).restoreIfUnwritten(job);
            return operation(actor,job);
        });
    }
    public Map<String,Object> updateMetadata(String actor,String cap,long version,String name,Visibility visibility){if(name==null||name.isBlank()||name.length()>100||visibility==null)throw invalid("能力名称和可见性必填");return tx.execute(s->{var c=owned(actor,cap,true);requireRevisionManaged(cap);expected(c,version);idle(c);if(visibility==Visibility.ORGANIZATIONS&&db.queryForObject("SELECT COUNT(*) FROM capability_visible_organization WHERE capability_id=?",Integer.class,cap)==0)throw invalid("组织可见需先配置组织范围");if(visibility!=Visibility.ORGANIZATIONS)db.update("DELETE FROM capability_visible_organization WHERE capability_id=?",cap);db.update("UPDATE capability SET name=?,visibility=?,version=version+1 WHERE id=?",name,visibility.name(),cap);audit(actor,"capability.metadata.update",cap);return get(actor,cap);});}
    public List<Map<String,Object>> publishedInterfaces(String actor,String cap){var visible=get(actor,cap);String revision=(String)visible.get("activeRevisionId");if(revision==null)return List.of();var snapshot=decode(db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,revision));return snapshot.interfaces().stream().map(i->{var out=new LinkedHashMap<String,Object>();out.put("interfaceId",i.interfaceId());out.put("key",i.key());out.put("path",i.path());out.put("protocol",i.protocol());out.put("protocolLabel",i.protocol().label);out.put("purpose",i.protocol().purpose);out.put("revisionId",revision);out.put("callGuide",PublishedCallGuide.forInterface(i));if(i.operation()!=null){
            out.put("operation",i.operation());
            if(i.protocol()==CapturePlans.Protocol.MODEL)out.put("logicalModel",i.operation().jsonValue());
        }else if(i.aiRouting()!=null)out.put("logicalModel",i.aiRouting().logicalModel());return (Map<String,Object>)out;}).toList();}
    public Map<String,Object> archive(String actor,String cap,long version){return tx.execute(s->{var c=owned(actor,cap,true);requireRevisionManaged(cap);expected(c,version);idle(c);if(c.get("active_revision_id")!=null)throw new ApiException(409,"UNPUBLISH_REQUIRED","需先下架能力");db.update("UPDATE capability SET status='ARCHIVED',version=version+1 WHERE id=?",cap);audit(actor,"capability.archive",cap);return get(actor,cap);});}
}
