package com.ciic.platform;

import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import static com.ciic.platform.CapabilityModels.*;
import static com.ciic.platform.GatewayInventory.map;

/** Converts a strict subset from full native documents. Has no gateway write client. */
@Service
final class NativeHttpDraftImport {
 private static final String COMMAND="native-http-draft.import";
 private static final Set<String> ANNOTATIONS=Set.of("higress.io/destination","higress.io/enable-rewrite","higress.io/rewrite-path",
     "higress.io/ignore-path-case","higress.io/proxy-next-upstream","higress.io/backend-protocol","kubectl.kubernetes.io/last-applied-configuration");
 record Selection(String name,String uid,String resourceVersion,String upstreamId){}
 record Confirmation(Selection selection,String confirmationVersion,String draftName,Integer expectedStatus,Boolean readOnlyCheck){}
 record Shape(String path,String upstreamPath){}
 private record Candidate(Map<String,Object> identity,Shape shape,Map<String,Object> upstream,String confirmationVersion){
  Map<String,Object> view(){return Map.of("identity",identity,"path",shape.path(),"upstreamPath",shape.upstreamPath(),
      "upstream",upstream,"confirmationVersion",confirmationVersion);}
 }
 private final GatewayInventory inventory;
 private final NativeIngressDependencies dependencies;
 private final CapabilityCatalog catalog;
 private final TransactionTemplate transaction;
 NativeHttpDraftImport(GatewayInventory inventory,NativeIngressDependencies dependencies,CapabilityCatalog catalog){
  this.inventory=inventory;this.dependencies=dependencies;this.catalog=catalog;
  transaction=new TransactionTemplate(Objects.requireNonNull(catalog.tx.getTransactionManager()));
  transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
 }
 Map<String,Object> prepare(String actor,Selection selection){
  inventory.authorizeIngressRead(actor);
  checkSelection(selection);
  return inventory.readIngress(()->candidate(selection).view());
 }
 Map<String,Object> confirm(String actor,Confirmation input,String idempotencyKey){
  inventory.authorizeIngressRead(actor);
  if(input==null||input.confirmationVersion()==null||!input.confirmationVersion().matches("[0-9a-f]{64}")||input.draftName()==null||
      input.draftName().isBlank()||input.draftName().length()>100||input.draftName().codePoints().anyMatch(Character::isISOControl))
   throw invalid("请先核对导入内容，再填写有效的草稿名称");
  checkSelection(input.selection());
  var check=new Probe("GET","",input.expectedStatus(),input.readOnlyCheck());
  validateProbe(check);
  String digest=catalog.vault.fingerprint(encode(input));
  return transaction.execute(status->{
   catalog.actorLock(actor);
   inventory.authorizeIngressRead(actor);
   String old=catalog.replay(actor,COMMAND,idempotencyKey,digest);
   if(old!=null)return result(actor,old);
   catalog.lockSelectableUpstream(input.selection().upstreamId());
   var candidate=inventory.readIngress(()->candidate(input.selection()));
   if(!candidate.confirmationVersion().equals(input.confirmationVersion()))throw NativeIngressDependencies.changed();
   var inputs=List.of(new InterfaceInput("http",candidate.shape().path(),CapturePlans.Protocol.HTTP,input.selection().upstreamId(),candidate.shape().upstreamPath(),check));
   String capability=KeyVault.id("cap"),revision=KeyVault.id("revision");
   catalog.db.update("INSERT INTO capability(id,owner_id,name,type,visibility) VALUES(?,?,?,?,?)",capability,actor,input.draftName().trim(),"HTTP","PRIVATE");
   var snapshot=catalog.build(actor,capability,inputs);
   catalog.db.update("INSERT INTO capability_revision(id,capability_id,number,snapshot_json,publication_base) VALUES(?,?,?,?,?)",revision,capability,1,encode(snapshot),"");
   catalog.db.update("UPDATE capability SET version=version+1 WHERE id=?",capability);
   catalog.remember(actor,COMMAND,idempotencyKey,digest,capability);
   catalog.audit(actor,COMMAND,capability);
   return result(actor,capability);
  });
 }
 private Map<String,Object> result(String actor,String capability){
  catalog.owned(actor,capability,false);
  var first=catalog.revisionRow("SELECT id FROM capability_revision WHERE capability_id=? AND number=1",capability);
  return Map.of("capabilityId",capability,"revisionId",first.get("id"));
 }
 private static void checkSelection(Selection selection){
  if(selection==null||selection.uid()==null||selection.resourceVersion()==null||selection.upstreamId()==null||
      !selection.upstreamId().matches("[A-Za-z0-9_-]{1,64}"))throw invalid("先预览路由并选择一条已核对的市场上游");
 }
 private Candidate candidate(Selection selection)throws Exception{
  var route=dependencies.selected(selection.name(),selection.uid(),selection.resourceVersion());
  var connection=inventory.connection;
  var shape=shape(route.resource(),connection.ingressClass);
  var source=dependencies.source(route);
  var plugins=dependencies.plugins(route);
  requireNoPolicies(plugins);
  var upstream=upstream(selection,source);
  var sourceAgain=dependencies.source(route);
  var pluginsAgain=dependencies.plugins(route);
  var upstreamAgain=upstream(selection,sourceAgain);
  dependencies.selected(selection.name(),selection.uid(),selection.resourceVersion());
  if(!source.equals(sourceAgain)||!plugins.members().equals(pluginsAgain.members())||!plugins.plugins().equals(pluginsAgain.plugins())||!upstream.equals(upstreamAgain))
   throw NativeIngressDependencies.changed();
  // A collection-wide resource version may change on unrelated Kubernetes writes; bind each member instead.
  var fingerprint=catalog.vault.fingerprint(encode(List.of("native-http-draft/v1",connection.targetDigest(),selection,shape,
      source.link(),source.bridgeVersion(),new TreeMap<>(plugins.members()),upstream.get("upstreamId"),upstream.get("version"),upstream.get("name"))));
  return new Candidate(route.identity(),shape,upstream,fingerprint);
 }
 private Map<String,Object> upstream(Selection selection,NativeIngressDependencies.Source source){
  var rows=dependencies.registrations(source.target().source()).stream().filter(row->selection.upstreamId().equals(row.get("id"))).toList();
  var upstream=NativeIngressDependencies.projectRegistrations(source.row(),source.link(),rows).stream().findFirst()
       .orElseThrow(()->unsupported("所选市场上游未登记到这条路由的服务来源，请先核对上游"));
  if(!"MATCHED".equals(upstream.get("state")))throw unsupported("所选市场上游与原生来源的身份或版本不一致，请先在上游服务资源核对");
  if(!"HTTP".equals(rows.getFirst().get("scheme"))||!"PASS_THROUGH".equals(upstream.get("authMode")))
   throw unsupported("当前仅支持 HTTP 上游且不替换转发凭据；不会改用其他协议、删除请求凭据或复制固定密钥");
  return upstream;
 }
 static Shape shape(Map<String,Object> resource,String ingressClass){
  var metadata=map(resource.get("metadata"));var annotations=map(metadata.get("annotations"));var spec=map(resource.get("spec"));
  if(metadata.get("deletionTimestamp")!=null||metadata.containsKey("ownerReferences")||
      !Set.of("higress.io/domain_higress-default-domain").containsAll(map(metadata.get("labels")).keySet())||
      map(metadata.get("labels")).values().stream().anyMatch(v->!"true".equals(v)))
   throw unsupported("此路由正在删除、带有管理归属或使用了未支持的标签，不能作为独立草稿导入");
  if(!ingressClass.equals(spec.get("ingressClassName")))throw unsupported("路由未明确使用当前网关类");
  if(spec.containsKey("tls"))throw unsupported("此路由绑定了 TLS，现有草稿导入不能保留证书配置");
  if(!spec.keySet().equals(Set.of("ingressClassName","rules"))||!(spec.get("rules") instanceof List<?> rules)||rules.size()!=1)
   throw unsupported("只支持一条路径且没有默认后端的 HTTP 路由；不会省略其他匹配或转发规则");
  var rule=map(rules.getFirst());
  if(rule.containsKey("host"))throw unsupported("此路由指定了访问域名，现有草稿导入不能保留域名与 HTTPS 语义");
  var http=map(rule.get("http"));
  if(!rule.keySet().equals(Set.of("http"))||!http.keySet().equals(Set.of("paths"))||!(http.get("paths") instanceof List<?> paths)||paths.size()!=1)
   throw unsupported("只支持一条 HTTP 路径；不会丢弃其他匹配条件");
  var path=map(paths.getFirst());
  if(!path.keySet().equals(Set.of("path","pathType","backend"))||!"Exact".equals(path.get("pathType")))
   throw unsupported("只支持精确匹配路径；不会把前缀或正则匹配改成精确匹配");
  if(!ANNOTATIONS.containsAll(annotations.keySet()))
   throw unsupported("路由包含尚不能保留的额外设置，例如请求匹配、请求头处理或路由策略；请先核对原生配置");
  if(!"false".equals(annotations.get("higress.io/ignore-path-case"))||!"off".equals(annotations.get("higress.io/proxy-next-upstream")))
   throw unsupported("无法确认大小写匹配方式与不重试设置一致；不会套用市场默认值");
  if(!"HTTP".equals(annotations.getOrDefault("higress.io/backend-protocol","HTTP")))
   throw unsupported("此路由使用了当前导入不支持的上游连接协议");
  if(!"true".equals(annotations.get("higress.io/enable-rewrite")))
   throw unsupported("此路由没有明确的转发路径改写；不会自动添加改写");
  String external=path.get("path") instanceof String value?value:null;
  String internal=annotations.get("higress.io/rewrite-path") instanceof String value?value:null;
  try{CapturePlans.validateRoute(external,CapturePlans.Protocol.HTTP);CapturePlans.validateRoute(internal,CapturePlans.Protocol.HTTP);}
  catch(ApiException e){throw unsupported("调用路径或转发路径含现有草稿不能表达的字符或匹配方式");}
  return new Shape(external,internal);
 }
 static void requireNoPolicies(NativeIngressPluginBindings.Catalog catalog){
  for(var plugin:catalog.plugins())for(var rule:plugin.rules()){
   if(!"DISABLED".equals(rule.declaredState())||rule.scopes().stream().anyMatch(scope->scope.endsWith("UNVERIFIED")))
    throw unsupported("路由可能受插件或鉴权策略影响；不能证明这些规则可完整保留，因此没有生成草稿");
  }
 }
 private static ApiException unsupported(String reason){return new ApiException(409,"NATIVE_HTTP_DRAFT_UNSUPPORTED",reason);}
}
