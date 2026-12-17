package com.ciic.platform;

import java.util.*;
import java.util.function.Function;

/** Exact scoped changes to the stock key-auth resource. This class never performs I/O. */
final class LegacyMcpKeyAuth {
 static final String NAME="key-auth.internal";
 private static final String DENY="platform-deny-ungranted";
 private static final Set<String> SELECTORS=Set.of("ingress","domain","service","configDisable","config");
 private final Scope scope;
 private final Map<String,Object> temporary;
 private final Function<Object,String> digest;

 record Scope(String namespace,String formal,String preview,String consumer) {
  Scope {
   String path=LegacyMcpIngress.mountForNativeName(formal);
   String previewPath=LegacyMcpIngress.mountForNativeName(preview);
   if(!NativeGatewayConnection.dns(namespace)||path==null||previewPath==null||!formal.endsWith(".internal")
       ||!preview.equals(consumer)
       ||!consumer.matches("platform-probe-[a-f0-9]{32}"))throw conflict();
  }
  Set<String> routes(){return Set.of(formal,preview);}
 }
 /** No credentials in the receipt. The digest must use the platform's keyed fingerprint. */
 record Receipt(String uid,String policy,String formalRule,String previewRule,String temporaryConsumer) {}
 record Observation(Receipt receipt,String resourceVersion) {}
 static void requireSameObservation(Observation observed,Observation current){
  if(observed==null||!observed.equals(current))throw new ApiException(409,"NATIVE_VERSION_CONFLICT",
   "核对鉴权后网关资源发生变化，未覆盖原生配置");
 }
 enum Change { PREPARE, SWITCH, RETIRE, REMOVE_PREVIEW }

 static LegacyMcpKeyAuth forPublication(CapabilityNativeAdapter n,Map<String,Object> job,LegacyMcpIngress.Routes routes){
  if(n.connection.mode!=NativeGatewayConnection.Mode.KUBERNETES||!n.sharedNativeAuth||!NAME.equals(n.connection.authPlugin))throw conflict();
  var scope=new Scope(n.connection.namespace,routes.formal().name(),routes.preview().name(),LegacyMcpRevision.previewName(job.get("id")));
  String key=(String)n.context(job).get("probeKey");
  return new LegacyMcpKeyAuth(scope,key,value->n.catalog.vault.fingerprint("legacy-mcp-key-auth:v1:"+n.hashing.digest(value)));
 }

 LegacyMcpKeyAuth(Scope scope,String key,Function<Object,String> digest){
  if(key==null||key.isBlank()||key.chars().anyMatch(c->c<=32||c>=127))throw conflict();
  this.scope=scope;this.temporary=NativeServiceCredentials.consumer(scope.consumer(),key);
  this.digest=Objects.requireNonNull(digest);
 }

 Observation observe(Map<String,Object> resource){return inspect(resource).observation();}
 boolean hasCommittedFormal(Receipt receipt){return !digest.apply(null).equals(receipt.formalRule());}
 boolean noActivePreview(Receipt receipt){return digest.apply(null).equals(receipt.previewRule())&&digest.apply(null).equals(receipt.temporaryConsumer());}

 /** A new publication can use an existing formal rule only via its last successful receipt. */
 Map<String,Object> project(Map<String,Object> live,Receipt expected,Change change){
  var state=inspect(live);
  if(expected==null){
   if(change!=Change.PREPARE||state.formal()!=null||state.preview()!=null||state.temporary()!=null)throw conflict();
  }else if(!expected.equals(state.observation().receipt()))throw conflict();

  var formal=state.formal();var preview=state.preview();var consumers=new ArrayList<Object>(state.consumers());
  switch(change){
   case PREPARE -> {
    if(preview!=null||state.temporary()!=null||(formal!=null&&allowed(rule(formal)).contains(scope.consumer())))throw conflict();
    consumers.add(temporary);
    preview=authorization(scope.preview(),Set.of(scope.consumer()));
   }
   case SWITCH -> {
    requireTemporary(state);
    if(!Set.of(scope.consumer()).equals(allowed(rule(preview))))throw conflict();
    var allow=new TreeSet<String>();
    if(formal!=null)allow.addAll(allowed(rule(formal)));
    // Only already registered Market application identities or the empty-grant sentinel may be carried forward.
    if(allow.remove(DENY)&&!allow.isEmpty())throw conflict();
    if(allow.stream().anyMatch(name->!name.matches("app-[a-f0-9]{32}")||!registeredApp(state,name)))throw conflict();
    allow.add(scope.consumer());
    formal=authorization(scope.formal(),allow);
   }
   case RETIRE -> {
    requireTemporary(state);
    if(formal==null||!Set.of(scope.consumer()).equals(allowed(rule(preview))))throw conflict();
    var allow=new TreeSet<>(allowed(rule(formal)));
    if(!allow.remove(scope.consumer()))throw conflict();
    if(allow.isEmpty())allow.add(DENY);
    formal=authorization(scope.formal(),allow);
    preview=authorization(scope.preview(),Set.of(DENY));
    consumers.remove(state.temporary());
   }
   case REMOVE_PREVIEW -> {
    // The caller must independently prove the exact preview UID is gone and the prefix is unoccupied.
    if(formal==null||allowed(rule(formal)).contains(scope.consumer())||state.temporary()!=null
       ||!Set.of(DENY).equals(allowed(rule(preview))))throw conflict();
    preview=null;
   }
  }

  return replace(live,state,formal,preview,consumers);
 }

 /** Compensation only subtracts this job's identity. A mounted route never becomes unauthenticated. */
 Map<String,Object> withdraw(Map<String,Object> live,Receipt expected){
  var state=inspect(live);
  if(!state.observation().receipt().equals(expected))throw conflict();
  var consumers=new ArrayList<Object>(state.consumers());
  if(state.temporary()!=null)consumers.remove(state.temporary());
  return replace(live,state,withoutTemporary(state.formal(),scope.formal()),
   withoutTemporary(state.preview(),scope.preview()),consumers);
 }

 private Object withoutTemporary(Object current,String name){
  if(current==null)return null;
  var allow=new TreeSet<>(allowed(rule(current)));
  if(!allow.remove(scope.consumer()))return current;
  if(allow.isEmpty())allow.add(DENY);
  return authorization(name,allow);
 }

 private Map<String,Object> replace(Map<String,Object> live,State state,Object formal,Object preview,List<Object> consumers){
  var nextRules=new ArrayList<Object>();
  for(Object entry:state.rules()){
   if(entry==state.formal()){if(formal!=null)nextRules.add(formal);}
   else if(entry==state.preview()){if(preview!=null)nextRules.add(preview);}
   else nextRules.add(entry);
  }
  if(state.formal()==null&&formal!=null)nextRules.add(formal);
  if(state.preview()==null&&preview!=null)nextRules.add(preview);
  var nextDefaults=new LinkedHashMap<>(state.defaults());nextDefaults.put("consumers",consumers);
  var nextSpec=new LinkedHashMap<>(state.spec());nextSpec.put("defaultConfig",nextDefaults);nextSpec.put("matchRules",nextRules);
  var result=new LinkedHashMap<>(live);result.put("spec",nextSpec);
  inspect(result); // Do not persist a target whose own scope cannot be checked on reentry.
  return result;
 }

 private void requireTemporary(State state){if(state.temporary()==null||state.preview()==null)throw conflict();}
 private static boolean registeredApp(State state,String name){
  return state.consumers().stream().map(LegacyMcpKeyAuth::rule).anyMatch(c->name.equals(c.get("name"))
   &&Boolean.TRUE.equals(c.get("in_header"))&&Boolean.FALSE.equals(c.get("in_query"))
   &&List.of("Authorization").equals(c.get("keys"))&&strings(c.get("credentials"),false).stream().allMatch(k->k.startsWith("Bearer ")&&k.length()>7));
 }

 private record State(Observation observation,Map<String,Object> spec,Map<String,Object> defaults,
                      List<?> rules,List<?> consumers,Object formal,Object preview,Object temporary) {}
 private State inspect(Map<String,Object> resource){
  if(resource==null||!"extensions.higress.io/v1alpha1".equals(resource.get("apiVersion"))||!"WasmPlugin".equals(resource.get("kind")))throw conflict();
  var metadata=rule(resource.get("metadata"));
  if(!NAME.equals(metadata.get("name"))||!scope.namespace().equals(metadata.get("namespace"))
     ||metadata.get("deletionTimestamp")!=null||!(metadata.get("uid") instanceof String uid)||uid.isBlank()
     ||!(metadata.get("resourceVersion") instanceof String version)||version.isBlank())throw conflict();
  var spec=rule(resource.get("spec"));
  if(!"AUTHN".equals(spec.get("phase"))||!Integer.valueOf(310).equals(spec.get("priority"))
     ||!Set.of("FAIL_OPEN","FAIL_CLOSE").contains(Objects.toString(spec.get("failStrategy"),""))
     ||!Boolean.FALSE.equals(spec.get("defaultConfigDisable")))throw conflict();
  NativeScopedAuthGuard.requireSafeSpec(spec);
  var defaults=rule(spec.get("defaultConfig"));
  if(!Boolean.FALSE.equals(defaults.get("global_auth"))||defaults.containsKey("allow"))throw conflict();
  if(!(defaults.get("consumers") instanceof List<?> consumers)||!(spec.getOrDefault("matchRules",List.of()) instanceof List<?> rules))throw conflict();
  var known=new HashSet<String>();var keyOwners=new HashSet<String>();Object identity=null;
  for(Object raw:consumers){
   var row=rule(raw);
   if(!(row.get("name") instanceof String name)||name.isBlank()||!known.add(name)||DENY.equals(name))throw conflict();
   for(String credential:strings(row.get("credentials"),false))if(!keyOwners.add(credential))throw conflict();
   if(scope.consumer().equals(name)){
    if(!temporary.equals(row))throw conflict();
    identity=raw;
   }else if(!Collections.disjoint(strings(row.get("credentials"),false),strings(temporary.get("credentials"),false)))throw conflict();
  }
  // Reject mixed scope rather than splitting, and never normalize or reorder unrelated rules.
  NativeSharedRouteRules.select(resource,scope.routes());
  Object formal=null,preview=null;
  for(Object raw:rules){
   var row=rule(raw);
   if(!SELECTORS.containsAll(row.keySet())||(row.containsKey("configDisable")&&!(row.get("configDisable") instanceof Boolean)))throw conflict();
   var names=strings(row.get("ingress"),false);
   boolean targetFormal=names.contains(scope.formal()),targetPreview=names.contains(scope.preview());
   var config=rule(row.getOrDefault("config",Map.of()));
   Set<String> allow=config.containsKey("allow")?strings(config.get("allow"),true):Set.of();
   if(targetFormal||targetPreview){
    if(names.size()!=1||Boolean.TRUE.equals(row.get("configDisable"))||!Set.of("allow").equals(config.keySet())||allow.isEmpty())throw conflict();
    if(targetFormal){if(formal!=null)throw conflict();formal=raw;}
    if(targetPreview){if(preview!=null)throw conflict();preview=raw;}
   }else if(allow.contains(scope.consumer())||config.containsKey("consumers"))throw conflict();
  }
  var fixedSpec=new LinkedHashMap<>(spec);fixedSpec.remove("matchRules");
  var fixedDefaults=new LinkedHashMap<>(defaults);fixedDefaults.remove("consumers");fixedSpec.put("defaultConfig",fixedDefaults);
  var policy=Map.of("spec",fixedSpec,"labels",rule(metadata.getOrDefault("labels",Map.of())),
   "annotations",rule(metadata.getOrDefault("annotations",Map.of())));
  var receipt=new Receipt(uid,digest.apply(policy),digest.apply(formal),digest.apply(preview),digest.apply(identity));
  return new State(new Observation(receipt,version),spec,defaults,rules,consumers,formal,preview,identity);
 }

 private static Set<String> allowed(Map<String,Object> input){return strings(rule(input.get("config")).get("allow"),false);}
 private static Map<String,Object> authorization(String route,Set<String> allow){
  return Map.of("ingress",List.of(route),"config",Map.of("allow",List.copyOf(new TreeSet<>(allow))));
 }
 private static Set<String> strings(Object input,boolean allowEmpty){
  if(!(input instanceof List<?> values)||!allowEmpty&&values.isEmpty())throw conflict();
  var result=new LinkedHashSet<String>();
  for(Object value:values)if(!(value instanceof String text)||text.isBlank()||!result.add(text))throw conflict();
  return result;
 }
 private static Map<String,Object> rule(Object input){if(!(input instanceof Map<?,?>))throw conflict();return GatewayInventory.map(input);}
 private static ApiException conflict(){return NativeSharedRouteRules.conflict();}
}
