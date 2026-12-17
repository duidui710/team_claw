package com.ciic.platform;

import java.util.*;
import static com.ciic.platform.CapabilityModels.*;
import static com.ciic.platform.GatewayInventory.map;

/** The Console API owns the declaration and its generated Ingress. Kubernetes is a read witness. */
final class MarketNativeAiRoute {
    static final String PATH = "/market/native-ai-routes/";
    static final String API = "/v1/ai/routes";
    static final String NATIVE_MODEL_HEADER = "x-higress-llm-model";
    static final String NATIVE_MODEL_MATCH = "higress.io/exact-match-header-" + NATIVE_MODEL_HEADER;
    static final String NATIVE_METHOD_MATCH = "higress.io/exact-match-pseudo-header-method";
    private static final String PREFIX = "ai-route-";
    private static final String SUFFIX = ".internal";
    private final CapabilityNativeAdapter n;
    private final GatewayInventory inventory;

    MarketNativeAiRoute(CapabilityNativeAdapter n) {
        this.n = n;
        inventory = new GatewayInventory(n.connection, null);
    }

    static boolean uses(Interface i) { return i.nativeAiProvider() != null; }
    static boolean usesNativeModel(Interface i) {
        // Limited to the paths with verified request-body support in the pinned model-router.
        return uses(i) && i.operation()!=null && i.operation().source()==null && "model".equals(i.operation().jsonField())
                && supportsNativeModel(i.protocol(),i.path());
    }
    static boolean supportsNativeModel(CapturePlans.Protocol protocol,String path) {
        return (protocol==CapturePlans.Protocol.MODEL || protocol==CapturePlans.Protocol.OPENAI_EMBEDDINGS)
                && path!=null && path.endsWith(protocol.path);
    }
    static String mount(String name) { return PREFIX + name + SUFFIX; }
    static boolean runtimeName(String name) {
        return name != null && name.matches("ai-route-market-(?:model|probe)-[a-z0-9-]{1,41}\\.internal");
    }
    static String path(String runtime) {
        if (!runtimeName(runtime)) throw conflict();
        return PATH + runtime.substring(PREFIX.length(), runtime.length() - SUFFIX.length());
    }
    static String exactPath(String path) {
        // The pinned AI API accepts PRE only; the controller compiles the literal as a full-path RE2 match.
        if (path == null || !path.matches("/[A-Za-z0-9/_~-]+"))
            throw invalid("AI 路由的精确路径仅支持英文字母、数字、斜线、下划线、波浪线和连字符");
        return path;
    }

    static String previewSegment(String key, String interfaceId) {
        // Dots are legal in a Market key, not in a literal native FullPathRegex.
        // Use a reserved, collision-free segment; normal keys start with a letter.
        return key.indexOf('.') < 0 ? key : "_" + interfaceId;
    }

    void verifyReady(Map<String,Object> job, Interface i, Runnable lease) {
        if (n.connection.mode != NativeGatewayConnection.Mode.KUBERNETES || !n.sharedNativeAuth || n.nativeAiConsole == null)
            throw new ApiException(503,"NATIVE_AI_PUBLICATION_UNAVAILABLE","原生 AI 路由需要网关管理连接与原生共享鉴权");
        n.nativeAiConsole.enabled();
        NativeScopedAuthGuard.requireNativeSdkSafe(authResources());
        exactPath(i.path());
        if (!"UNPUBLISH".equals(job.get("kind"))) {
            var provider=n.nativeAiConsole.call("GET","/v1/ai/providers/"+i.nativeAiProvider(),null);
            var data=body(provider);
            String authMode=n.catalog.db.queryForObject("SELECT auth_mode FROM upstream WHERE id=?",String.class,i.upstreamId());
            if (!i.nativeAiProvider().equals(data.get("name")) || !Objects.equals(authMode,NativeAiProviderAccess.configuredMode(data))
                    || !"openai/v1".equals(data.get("protocol")))
                throw new ApiException(409,"NATIVE_AI_PROVIDER_CHANGED","所选 AI 服务提供者与已保存的配置不一致");
            var options=ConsoleRouteOptions.get(n.catalog,job.get("revision_id").toString(),i.interfaceId());
            if (!options.isEmpty())
                throw invalid("旧普通路由的附加设置不能自动搬到 AI 路由，请核对这些设置后重新发布");
            if ("RELEASE".equals(job.get("kind"))) {
                var nativeFailover=new NativeModelFailoverPublication(n);
                if(nativeFailover.selected(i)) {
                    NativeModelFailoverPublication.requireProviderWithoutRetry(data.get("rawConfigs"));
                    nativeFailover.preflight(i,lease);
                }
                NativeModelSplit.ensure(n.nativeAiConsole,i,data,lease);
            }
        }
    }

    Map<String,Object> desired(Map<String,Object> job, Interface i, boolean preview, Map<String,Object> live) {
        String runtime=preview?n.hidden(job,i):n.stable(i);
        String logical=path(runtime).substring(PATH.length());
        String cap=job.get("capability_id").toString();
        var consumers=new TreeSet<String>();
        if(preview) consumers.add(n.probeIdentity(job,i).consumer());
        else {
            consumers.addAll(n.allowed(i,n.grants(job)));
            var market=MarketTrialConsumer.formal(n.catalog,i);
            if(market!=null)consumers.add(market.consumer());
        }
        if(consumers.isEmpty()) consumers.add("platform-deny-ungranted");
        var auth=Map.of("enabled",true,"allowedConsumers",List.copyOf(consumers));
        if (!preview && live != null && Set.of("GRANT","REVOKE").contains(job.get("kind"))) {
            var out=n.copy(live);
            map(out.get("spec")).put("authConfig",auth);
            return out;
        }
        boolean nativeModel=usesNativeModel(i);
        boolean legacySelector=OperationSelectorNative.usesSelector(i) && !nativeModel;
        var predicates=new ArrayList<Map<String,Object>>();
        predicates.add(predicate(":method", i.probe().method()));
        if (legacySelector) predicates.add(predicate(OperationScope.HEADER,i.operation().dispatchValue()));
        var headerControl=new LinkedHashMap<String,Object>();
        headerControl.put("enabled",true);
        headerControl.put("response",Map.of("set",List.of(Map.of("key","X-Platform-Revision","value",job.get("revision_id")))));
        var removeHeaders=new ArrayList<String>();
        if(legacySelector)removeHeaders.add(OperationScope.HEADER);
        if(nativeModel)removeHeaders.add(NATIVE_MODEL_HEADER);
        if(Boolean.TRUE.equals(n.catalog.db.queryForObject("SELECT auth_mode='GATEWAY_ONLY' FROM upstream WHERE id=?",Boolean.class,i.upstreamId())))
            removeHeaders.add("Authorization");
        if(!removeHeaders.isEmpty())headerControl.put("request",Map.of("remove",removeHeaders));
        var declaration=new LinkedHashMap<String,Object>();
        declaration.put("name",logical);
        declaration.put("pathPredicate", Map.of("matchType","PRE","matchValue",exactPath(preview?n.hiddenPath(job,i):i.path()),"caseSensitive",true));
        declaration.put("headerPredicates",predicates);
        if(nativeModel)declaration.put("modelPredicates",List.of(modelPredicate(i.operation().jsonValue())));
        declaration.put("upstreams",NativeModelSplit.upstreams(i));
        declaration.put("authConfig",auth);
        declaration.put("proxyNextUpstream",Map.of("enabled",false));
        var configs=new LinkedHashMap<String,String>();
        configs.put("higress.io/full-path-regex","true");
        if(i.operation()!=null && !nativeModel)configs.put(OperationScope.ANNOTATION,encode(i.operation()));
        declaration.put("customConfigs",configs);
        declaration.put("customLabels",Map.of("platform.ciic.com/managed-by",n.connection.managedBy,"platform.ciic.com/capability",cap));
        declaration.put("headerControl",headerControl);
        if(!preview && i.cors()!=null && !RouteCors.usePlugin(i.cors())) {
            var c=i.cors();
            declaration.put("cors",Map.of("enabled",true,"allowOrigins",nonnull(c.allowedOrigins()),"allowMethods",c.allowedMethods(),
                    "allowHeaders",nonnull(c.allowedHeaders()),"exposeHeaders",nonnull(c.exposedHeaders()),"allowCredentials",c.allowCredentials(),"maxAge",c.maxAgeSeconds()));
        }
        if(!preview && live!=null && job.get("previous_revision_id") instanceof String prior) {
            var original=decode(n.catalog.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,prior))
                .interfaces().stream().filter(old->old.interfaceId().equals(i.interfaceId())).findFirst();
            var liveSpec=map(live.get("spec"));
            if(original.isPresent() && Objects.equals(original.get().cors(),i.cors())) {
                if(liveSpec.containsKey("cors")) declaration.put("cors",liveSpec.get("cors"));
                else declaration.remove("cors");
            }
        }
        return n.resource("market.ciic.com/v1","NativeAiRoute",logical,cap,normalized(declaration),Map.of());
    }

    // Read the declaration through the official API. The ordinary read endpoint
    // exposes the generated Ingress resourceVersion, so no ConfigMap RBAC is added.
    void verifyConsoleTarget() {
        if(n.connection.mode!=NativeGatewayConnection.Mode.KUBERNETES || !n.sharedNativeAuth || n.nativeAiConsole==null)throw unavailable();
        n.nativeAiConsole.enabled();
        try {
            var actual=inventory.get(n.ingress+"default",true);
            if(actual==null) {
                // The default route is optional. Use an existing ordinary route as a
                // read-only anchor when operators intentionally removed the default.
                var listed=inventory.list(n.ingress.substring(0,n.ingress.length()-1)).stream()
                    .map(r->map(r.get("metadata")))
                    .filter(meta->meta.get("deletionTimestamp")==null
                            && !"true".equals(map(meta.get("labels")).get("higress.io/internal"))
                            && meta.get("name") instanceof String name && name.matches("[a-z0-9][a-z0-9.-]{0,252}"))
                    .findFirst().orElseThrow(MarketNativeAiRoute::conflict);
                // Kubernetes list items omit TypeMeta; validate the individual object instead.
                actual=inventory.get(n.ingress+listed.get("name"),true);
                if(!sameVersion(listed,actual))throw conflict();
            }
            String anchor=map(actual.get("metadata")).get("name").toString();
            identity(actual,"Ingress",anchor);
            var console=consoleRead("/v1/routes/"+anchor);
            if(console==null || !anchor.equals(console.get("name"))
                    || !Objects.equals(n.resourceVersion(actual),console.get("version"))
                    || !sameVersion(map(actual.get("metadata")),inventory.get(n.ingress+anchor,true)))throw conflict();
        } catch(ApiException e) { throw e; }
        catch(InterruptedException e) { Thread.currentThread().interrupt(); throw unavailable(); }
        catch(Exception e) { throw unavailable(); }
    }

    private Map<String,Object> consoleRead(String path) {
        try { return body(n.nativeAiConsole.call("GET",path,null)); }
        catch(ApiException e) { if(e.status==404)return null;throw e; }
    }

    Map<String,Object> read(String path) {
        String name=logical(path);
        String runtime=mount(name);
        try {
            var declaration=consoleRead(API+"/"+name);
            var route=inventory.get(n.ingress+runtime,true);
            var fallback=inventory.get(n.ingress+PREFIX+name+".fallback.internal",true);
            if(declaration==null && route==null && fallback==null) return null;
            if(declaration==null || route==null || fallback!=null)throw conflict();
            var routeMeta=map(route.get("metadata"));
            String routeUid=identity(route,"Ingress",runtime);
            var stockMount=consoleRead("/v1/routes/"+runtime);
            if(stockMount==null || !runtime.equals(stockMount.get("name")) || !n.resourceVersion(route).equals(stockMount.get("version")))throw conflict();
            if(!name.equals(declaration.get("name")) || !(declaration.get("version") instanceof String version) || !version.matches("[0-9]+"))throw conflict();
            var labels=map(routeMeta.get("labels"));
            if(!"true".equals(labels.get("higress.io/internal"))
                    || !n.connection.ingressClass.equals(map(route.get("spec")).get("ingressClassName")))throw conflict();
            var spec=normalized(declaration);
            var owners=map(spec.get("customLabels"));
            for(String label:List.of("platform.ciic.com/managed-by","platform.ciic.com/capability"))
                if(!(owners.get(label) instanceof String) || !Objects.equals(owners.get(label),labels.get(label)))throw conflict();
            verifyMount(spec,route);
            var again=consoleRead(API+"/"+name);
            if(again==null || !version.equals(again.get("version")) || !sameVersion(routeMeta,inventory.get(n.ingress+runtime,true)))throw conflict();
            var view=n.copy(n.resource("market.ciic.com/v1","NativeAiRoute",name,owners.get("platform.ciic.com/capability").toString(),spec,Map.of()));
            var meta=map(view.get("metadata"));
            meta.put("uid",routeUid);
            meta.put("resourceVersion",version+":"+stockMount.get("version"));
            return view;
        } catch(ApiException e) { throw e; }
        catch(InterruptedException e) { Thread.currentThread().interrupt(); throw unavailable(); }
        catch(Exception e) { throw unavailable(); }
    }

    void step(Map<String,Object> job,String key,Interface i,boolean preview,boolean remove,Runnable lease) {
        String id=job.get("id").toString(),cap=job.get("capability_id").toString();
        String path=path(preview?n.hidden(job,i):n.stable(i));
        lease.run();
        var current=read(path);
        n.owned(current,cap);
        var records=n.catalog.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",id,key);
        Map<String,Object> row;
        if(records.isEmpty()) {
            var bindings=n.catalog.db.queryForList("SELECT resource_uid,spec_digest FROM capability_native_binding WHERE capability_id=? AND resource_path=?",cap,path);
            if(!bindings.isEmpty())verifyBinding(job,path,bindings.getFirst(),current);
            else if(current!=null)throw conflict();
            if(remove && current==null)throw conflict();
            var target=remove?null:desired(job,i,preview,current);
            n.catalog.db.update("""
                INSERT INTO capability_native_step(job_id,step_key,resource_path,shared_resource,resource_uid,
                    baseline_digest,desired_digest,encrypted_baseline,encrypted_target)
                VALUES(?,?,?,FALSE,?,?,?,?,?)
                """,id,key,path,n.uid(current),n.digest(current),n.digest(target),encrypted(current,id,key),encrypted(target,id,key));
            row=n.catalog.db.queryForMap("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",id,key);
        }else row=records.getFirst();
        if(!path.equals(row.get("resource_path")))throw conflict();
        if("APPLIED".equals(row.get("state"))) {
            if(!matchesReceipt(row,current))throw conflict();
            return;
        }
        boolean recovering="AI_WRITING".equals(row.get("state"));
        if(recovering) {
            // Read back an exact new route; never replay an uncertain write. A formal
            // create is eligible only during a journaled replacement of an ordinary mount.
            boolean replacing=!preview && !remove && verifiedOrdinaryReplacement(job,i);
            if(!canRecoverCreate(preview,replacing,remove,path,row.get("resource_uid"),
                    n.digest(null).equals(row.get("baseline_digest")), n.uid(current),
                    n.digest(current).equals(row.get("desired_digest"))))throw conflict();
            if(!n.digest(desired(job,i,preview,null)).equals(row.get("desired_digest")))throw conflict();
        } else if(!"PLANNED".equals(row.get("state")) || !Objects.equals(n.uid(current),row.get("resource_uid"))
                || !n.digest(current).equals(row.get("baseline_digest")))throw conflict();
        var wanted=decoded(row,"encrypted_target");
        if(!n.digest(wanted).equals(row.get("desired_digest")))throw conflict();
        var actual=current;
        String priorState=recovering?"AI_WRITING":"PLANNED";
        if(recovering) {
            var resources=authResources();
            NativeScopedAuthGuard.requireNativeSdkSafe(resources);
            var auth=auth(resources);
            var runtime=mount(logical(path));
            verifyCreateRecoveryAuth(id,preview,runtime,auth);
            requireAuth(auth,runtime,map(wanted.get("spec")));
            var confirmed=read(path);
            if(!Objects.equals(n.uid(current),n.uid(confirmed)) || !Objects.equals(n.resourceVersion(current),n.resourceVersion(confirmed))
                    || !n.digest(wanted).equals(n.digest(confirmed)))throw conflict();
        } else if(!n.digest(current).equals(n.digest(wanted))) {
            lease.run();
            if(n.catalog.db.update("UPDATE capability_native_step SET state='AI_WRITING' WHERE job_id=? AND step_key=? AND state='PLANNED'",id,key)!=1)throw conflict();
            priorState="AI_WRITING";
            lease.run();
            actual=write(path,wanted,current,cap);
        }else if(actual!=null)requireAuth(auth(),mount(logical(path)),map(actual.get("spec")));
        var applied=actual;
        String expectedState=priorState;
        n.catalog.tx.executeWithoutResult(tx->{
            lease.run();
            if(n.catalog.db.update("UPDATE capability_native_step SET state='APPLIED',applied_uid=?,native_ai_receipt_version=? WHERE job_id=? AND step_key=? AND state=?",
                    n.uid(applied),n.resourceVersion(applied),id,key,expectedState)!=1)throw conflict();
            bind(cap,path,applied);
        });
    }

    static boolean canRecoverCreate(boolean preview,boolean replacing,boolean remove,String path,Object beforeUid,
                                    boolean absentBaseline,String liveUid,boolean matchesIntent) {
        return !remove && (preview && path.startsWith(PATH+"market-probe-")
                || replacing && !preview && path.startsWith(PATH+"market-model-"))
                && beforeUid==null && absentBaseline && liveUid!=null && matchesIntent;
    }

    private boolean verifiedOrdinaryReplacement(Map<String,Object> job, Interface iface) {
        if(!"RELEASE".equals(job.get("kind")) || !"SWITCH".equals(job.get("phase"))
                || !(job.get("previous_revision_id") instanceof String previous))return false;
        var snapshot=decode(n.catalog.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=? AND capability_id=?",
                String.class,previous,job.get("capability_id")));
        var prior=snapshot.interfaces().stream().filter(i->i.interfaceId().equals(iface.interfaceId())&&!uses(i)).findFirst();
        if(prior.isEmpty())return false;
        var mountPath=n.ingress+n.stable(prior.get());
        var rows=n.catalog.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",
                job.get("id"),"replace-mount:"+iface.interfaceId());
        if(rows.size()!=1)return false;
        var row=rows.getFirst();
        if(!mountPath.equals(row.get("resource_path")) || !"APPLIED".equals(row.get("state")) || row.get("resource_uid")==null
                || row.get("applied_uid")!=null || !n.digest(null).equals(row.get("desired_digest")))return false;
        var baseline=decoded(row,"encrypted_baseline");
        n.owned(baseline,job.get("capability_id").toString());
        return Objects.equals(n.uid(baseline),row.get("resource_uid"))
                && n.digest(baseline).equals(row.get("baseline_digest")) && n.request(mountPath,"GET",null)==null;
    }

    private void verifyCreateRecoveryAuth(String job,boolean preview,String runtime,Map<String,Object> live) {
        var rows=n.catalog.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? AND step_key=?",
                job,preview?"probe-auth":"switch-auth");
        if(rows.size()!=1)throw conflict();
        var row=rows.getFirst();
        if(!"APPLIED".equals(row.get("state")) || !(n.wasm+n.connection.authPlugin).equals(row.get("resource_path"))
                || !Objects.equals(n.uid(live),row.get("applied_uid")))throw conflict();
        var baseline=decoded(row,"encrypted_target");
        if(!n.digest(baseline).equals(row.get("desired_digest")) || !otherAuthUnchanged(otherAuth(baseline,runtime),otherAuth(live,runtime)))throw conflict();
    }

    void verifyBinding(Map<String,Object> job,String path,Map<String,Object> binding,Map<String,Object> current) {
        if(!Objects.equals(n.uid(current),binding.get("resource_uid")))throw conflict();
        if(n.digest(current).equals(binding.get("spec_digest")))return;
        // An administrator may edit CORS natively without breaking market authorization.
        // Do not silently adopt a changed provider, target, match, or allow list.
        if(current==null || path.startsWith(PATH+"market-probe-"))throw conflict();
        var rows=n.catalog.db.queryForList("""
            SELECT s.* FROM capability_native_step s JOIN capability_job j ON j.id=s.job_id
            WHERE j.capability_id=? AND j.state='SUCCEEDED' AND s.resource_path=?
              AND s.state='APPLIED' AND s.applied_uid=? AND s.desired_digest=?
            ORDER BY s.sequence_id DESC LIMIT 1
            """,job.get("capability_id"),path,n.uid(current),binding.get("spec_digest"));
        if(rows.isEmpty())throw conflict();
        var previous=decoded(rows.getFirst(),"encrypted_target");
        if(!n.digest(previous).equals(binding.get("spec_digest")) || !withoutCors(current).equals(withoutCors(previous)))throw conflict();
    }

    // A rejected first write can leave AI_WRITING without a write receipt. Only
    // cancel it if the declaration and both Ingresses are absent and Key Auth is
    // exactly the state already journaled by switch-auth. Never replay the POST.
    boolean unmodifiedRerankCreate(Map<String,Object> job,Map<String,Object> row,Runnable lease) {
        String path=row.get("resource_path").toString(),key=row.get("step_key").toString();
        if(!"AI_WRITING".equals(row.get("state")) || !"RELEASE".equals(job.get("kind"))
                || !"SWITCH".equals(job.get("phase")) || !path.startsWith(PATH+"market-model-")
                || row.get("resource_uid")!=null || row.get("applied_uid")!=null || row.get("native_ai_receipt_version")!=null
                || !n.digest(null).equals(row.get("baseline_digest")) || decoded(row,"encrypted_baseline")!=null) return false;
        String id=job.get("id").toString(),cap=job.get("capability_id").toString();
        var snapshot=decode(n.catalog.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=? AND capability_id=?",
                String.class,job.get("revision_id"),cap));
        if(snapshot.interfaces().stream().noneMatch(i->PathRewriteNative.aiRerank(i)
                && key.equals("stable:"+i.interfaceId()) && path.equals(path(n.stable(i))))) return false;
        var target=decoded(row,"encrypted_target");
        n.owned(target,cap);
        if(!n.digest(target).equals(row.get("desired_digest"))) return false;
        lease.run();
        verifyConsoleTarget();
        if(read(path)!=null) return false;
        var authRows=n.catalog.db.queryForList("SELECT * FROM capability_native_step WHERE job_id=? AND step_key='switch-auth'",id);
        if(authRows.size()!=1)return false;
        var authRow=authRows.getFirst();
        var liveAuth=auth();
        return "APPLIED".equals(authRow.get("state")) && (n.wasm+n.connection.authPlugin).equals(authRow.get("resource_path"))
                && Objects.equals(n.uid(liveAuth),authRow.get("applied_uid")) && n.digest(liveAuth).equals(authRow.get("desired_digest"))
                && read(path)==null;
    }

    void rollback(Map<String,Object> job,Map<String,Object> row,Runnable lease) {
        String path=row.get("resource_path").toString(),cap=job.get("capability_id").toString();
        lease.run();
        var current=read(path);
        if("PLANNED".equals(row.get("state"))) {
            if(!Objects.equals(n.uid(current),row.get("resource_uid")) || !n.digest(current).equals(row.get("baseline_digest")))throw conflict();
            return;
        }
        if("AI_WRITING".equals(row.get("state")) && unmodifiedRerankCreate(job,row,lease)) {
            lease.run();
            if(n.catalog.db.update("UPDATE capability_native_step SET state='COMPENSATED' WHERE job_id=? AND step_key=? AND state='AI_WRITING'",
                    job.get("id"),row.get("step_key"))!=1)throw conflict();
            return;
        }
        if(!"APPLIED".equals(row.get("state")) || !matchesReceipt(row,current))throw conflict();
        var old=decoded(row,"encrypted_baseline");
        if(!n.digest(old).equals(row.get("baseline_digest")))throw conflict();
        // A deleted AI route also loses its plugin rules. Do not resurrect new
        // resources or credentials under a former identity after this boundary.
        if(current==null && old!=null)throw conflict();
        String id=job.get("id").toString(),key=row.get("step_key").toString();
        if(!n.digest(current).equals(n.digest(old))) {
            verifyConsoleTarget();
            lease.run();
            if(n.catalog.db.update("UPDATE capability_native_step SET state='AI_RESTORING' WHERE job_id=? AND step_key=? AND state='APPLIED'",id,key)!=1)throw conflict();
            lease.run();
            current=write(path,old,current,cap);
        }
        var restored=current;
        n.catalog.tx.executeWithoutResult(tx->{
            lease.run();
            n.catalog.db.update("UPDATE capability_native_step SET state='COMPENSATED',restored_uid=? WHERE job_id=? AND step_key=?",n.uid(restored),id,key);
            bind(cap,path,restored);
        });
    }

    private void bind(String capability,String path,Map<String,Object> resource) {
        n.catalog.db.update("""
            INSERT INTO capability_native_binding(capability_id,resource_path,resource_uid,spec_digest) VALUES(?,?,?,?)
            ON DUPLICATE KEY UPDATE resource_uid=VALUES(resource_uid),spec_digest=VALUES(spec_digest)
            """,capability,path,n.uid(resource),n.digest(resource));
    }
    private boolean matchesReceipt(Map<String,Object> row,Map<String,Object> actual) {
        return Objects.equals(n.uid(actual),row.get("applied_uid")) && Objects.equals(n.resourceVersion(actual),row.get("native_ai_receipt_version"))
                && n.digest(actual).equals(row.get("desired_digest"));
    }
    private String encrypted(Map<String,Object> resource,String id,String key) {
        return n.catalog.vault.encrypt(encode(resource),id+":"+key);
    }
    private Map<String,Object> decoded(Map<String,Object> row,String field) {
        return n.json.readValue(n.catalog.vault.decrypt(row.get(field).toString(),row.get("job_id")+":"+row.get("step_key")),Map.class);
    }
    private static Map<String,Object> withoutCors(Map<String,Object> resource) {
        var result=new LinkedHashMap<>(map(resource.get("spec")));
        result.remove("cors");return result;
    }

    private Map<String,Object> write(String path,Map<String,Object> target,Map<String,Object> baseline,String capability) {
        String name=logical(path),runtime=mount(name);
        var before=read(path);
        n.owned(before,capability);
        if(!Objects.equals(n.uid(before),n.uid(baseline)) || !Objects.equals(n.resourceVersion(before),n.resourceVersion(baseline))
                || !n.digest(before).equals(n.digest(baseline)))throw conflict();
        var resources=authResources();
        NativeScopedAuthGuard.requireNativeSdkSafe(resources);
        var oldAuth=auth(resources);
        var other=otherAuth(oldAuth,runtime);
        if (target==null) {
            if(n.nativeAiConsole.call("DELETE",API+"/"+name,null).status()!=204 || read(path)!=null)throw conflict();
            var after=auth();
            if(!otherAuthUnchanged(other,otherAuth(after,runtime)) || !NativeSharedRouteRules.select(after,Set.of(runtime)).isEmpty())throw conflict();
            return null;
        }
        n.owned(target,capability);
        var declaration=new LinkedHashMap<>(map(target.get("spec")));
        String method=before==null?"POST":"PUT";
        if(before!=null) declaration.put("version",n.resourceVersion(before).split(":",2)[0]);
        var response=n.nativeAiConsole.call(method,before==null?API:API+"/"+name,declaration);
        var reply=body(response);
        var live=read(path);
        var after=auth();
        if(response.status()!=(before==null?201:200) || live==null || !name.equals(reply.get("name"))
                || !n.resourceVersion(live).split(":",2)[0].equals(reply.get("version"))
                || !n.digest(target).equals(n.digest(live)) || (before!=null && !n.uid(before).equals(n.uid(live)))
                || !otherAuthUnchanged(other,otherAuth(after,runtime)))throw conflict();
        requireAuth(after,runtime,declaration);
        return live;
    }

    private Map<String,Object> auth(){return auth(authResources());}
    private Map<String,Object> auth(List<Map<String,Object>> resources){
        var matching=resources.stream().filter(r->n.connection.authPlugin.equals(map(r.get("metadata")).get("name"))).toList();
        if(matching.size()!=1)throw conflict();
        return matching.getFirst();
    }
    private static Map<String,Object> otherAuth(Map<String,Object> resource,String runtime){
        var rules=NativeSharedRouteRules.select(resource,Set.of(runtime));
        var spec=new LinkedHashMap<>(map(resource.get("spec")));
        var other=new ArrayList<>((List<?>)spec.getOrDefault("matchRules",List.of()));
        other.removeAll(rules);
        spec.put("matchRules",other);
        return Map.of("uid",map(resource.get("metadata")).get("uid"),"spec",spec);
    }
    static boolean otherAuthUnchanged(Map<String,Object> before,Map<String,Object> after){
        if(before.equals(after))return true;
        if(!Objects.equals(before.get("uid"),after.get("uid")))return false;
        var a=new LinkedHashMap<>(map(before.get("spec")));
        var b=new LinkedHashMap<>(map(after.get("spec")));
        return a.remove("matchRules") instanceof List<?> oldRules && b.remove("matchRules") instanceof List<?> newRules
                && a.equals(b) && disjointIngressScopes(oldRules) && disjointIngressScopes(newRules)
                && new HashSet<>(oldRules).equals(new HashSet<>(newRules));
    }
    private static boolean disjointIngressScopes(List<?> rules){
        var unique=new HashSet<String>();
        for(Object item:rules){
            var rule=map(item);
            if(!(rule.get("ingress") instanceof List<?> names) || names.isEmpty())return false;
            for(String key:List.of("domain","service"))
                if(rule.containsKey(key) && (!(rule.get(key) instanceof List<?> list) || !list.isEmpty()))return false;
            for(Object name:names)if(!(name instanceof String route) || !route.matches("[a-z0-9][a-z0-9.-]{0,252}") || !unique.add(route))return false;
        }
        return true;
    }
    private static void requireAuth(Map<String,Object> resource,String runtime,Map<String,Object> desired){
        var settings=map(desired.get("authConfig"));
        var allow=GatewayConsoleOperations.strings(settings.get("allowedConsumers"));
        if(!Boolean.TRUE.equals(settings.get("enabled")) || allow.isEmpty() || !authRulesEquivalent(
            List.of(authRule(List.of(runtime),allow)),NativeSharedRouteRules.select(resource,Set.of(runtime))))throw conflict();
    }
    static Map<String,Object> authRule(List<String> names,Collection<String> allowed){
        // Keep the in-memory rule the same shape as the native JSON. Credential
        // cleanup must see these allowlists before the journal serializes them.
        var config=Map.of("allow",List.copyOf(allowed));
        return names.size()==1 && runtimeName(names.getFirst())
            ? Map.of("ingress",names,"config",config,"configDisable",false)
            : Map.of("ingress",names,"config",config);
    }
    static boolean authRulesEquivalent(List<Object> first,List<Object> second){
        // The SDK sorts scope rules. AI rules are exact singletons; their order
        // among other disjoint route rules cannot change which rule applies.
        return ordinaryRules(first).equals(ordinaryRules(second)) && aiRules(first).equals(aiRules(second));
    }
    private static List<Object> ordinaryRules(List<Object> rules){return rules.stream().filter(r->!singletonAiRule(r)).toList();}
    private static List<Object> aiRules(List<Object> rules){
        return rules.stream().filter(MarketNativeAiRoute::singletonAiRule).map(r->{
            var rule=new LinkedHashMap<>(map(r));rule.putIfAbsent("configDisable",false);
            var config=new LinkedHashMap<>(map(rule.get("config")));
            if(config.get("allow") instanceof List<?> allow && allow.stream().allMatch(String.class::isInstance))
                config.put("allow",allow.stream().map(String.class::cast).sorted().toList());
            rule.put("config",config);return (Object)rule;
        }).sorted(Comparator.comparing(r->map(r).get("ingress").toString())).toList();
    }
    private static boolean singletonAiRule(Object rule){
        return map(rule).get("ingress") instanceof List<?> names && names.size()==1
                && names.getFirst() instanceof String name && runtimeName(name);
    }
    boolean probeAuthAfterPreviewRollback(Map<String,Object> job,Map<String,Object> record,Map<String,Object> live) {
        if(!"RELEASE".equals(job.get("kind")) || !Set.of("PREPARE","VERIFY_PREPARED").contains(job.get("phase"))
                || !"probe-auth".equals(record.get("step_key")) || !"APPLIED".equals(record.get("state"))
                || !(n.wasm+n.connection.authPlugin).equals(record.get("resource_path")) || live==null
                || !Objects.equals(n.uid(live),record.get("applied_uid")))return false;
        var target=decoded(record,"encrypted_target");
        if(!n.digest(target).equals(record.get("desired_digest")))return false;
        var deleted=new HashSet<String>();
        for(var route:n.catalog.db.queryForList("""
            SELECT * FROM capability_native_step WHERE job_id=? AND sequence_id>? AND step_key LIKE 'hidden:%'
              AND resource_path LIKE '/market/native-ai-routes/market-probe-%' AND state='COMPENSATED'
              AND resource_uid IS NULL AND applied_uid IS NOT NULL AND restored_uid IS NULL
            """,job.get("id"),record.get("sequence_id"))){
            var path=route.get("resource_path").toString();
            var expected=decoded(route,"encrypted_target");
            if(!n.digest(null).equals(route.get("baseline_digest")) || expected==null
                    || !n.digest(expected).equals(route.get("desired_digest")) || read(path)!=null)return false;
            n.owned(expected,job.get("capability_id").toString());
            deleted.add(mount(logical(path)));
        }
        return authAfterPreviewRollback(target,live,n.uid(live),deleted);
    }

    // The Console removes the exact key-auth rule when undoing a newly created AI route.
    // Accept only that side effect, backed by our completed route rollback and create receipt.
    boolean switchAuthAfterRerankRollback(Map<String,Object> job,Map<String,Object> record,Map<String,Object> live,Runnable lease) {
        if(!"RELEASE".equals(job.get("kind")) || !"VERIFY".equals(job.get("phase"))
                || !"switch-auth".equals(record.get("step_key")) || !"APPLIED".equals(record.get("state"))
                || !(n.wasm+n.connection.authPlugin).equals(record.get("resource_path")) || live==null
                || !Objects.equals(n.uid(live),record.get("applied_uid")))return false;
        var target=decoded(record,"encrypted_target");
        if(!n.digest(target).equals(record.get("desired_digest")))return false;
        var deleted=new HashSet<String>();
        String cap=job.get("capability_id").toString();
        var snapshot=decode(n.catalog.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=? AND capability_id=?",
                String.class,job.get("revision_id"),cap));
        for(var route:n.catalog.db.queryForList("""
            SELECT * FROM capability_native_step WHERE job_id=? AND sequence_id>? AND step_key LIKE 'stable:%'
              AND resource_path LIKE '/market/native-ai-routes/market-model-%' AND state='COMPENSATED'
              AND resource_uid IS NULL AND applied_uid IS NOT NULL AND restored_uid IS NULL
              AND native_ai_receipt_version IS NOT NULL
            """,job.get("id"),record.get("sequence_id"))){
            var path=route.get("resource_path").toString();
            if(snapshot.interfaces().stream().noneMatch(i->PathRewriteNative.aiRerank(i)
                    && ("stable:"+i.interfaceId()).equals(route.get("step_key")) && path.equals(path(n.stable(i)))))continue;
            var expected=decoded(route,"encrypted_target");
            if(!n.digest(null).equals(route.get("baseline_digest")) || expected==null
                    || !n.digest(expected).equals(route.get("desired_digest")))return false;
            n.owned(expected,cap);
            lease.run();
            if(read(path)!=null)return false;
            deleted.add(mount(logical(path)));
        }
        return authAfterFormalRerankRollback(target,live,n.uid(live),deleted);
    }

    // Restoring an existing native split route also restores its singleton Key Auth
    // rule. The sibling branch rules still need the journaled switch-auth rollback.
    boolean switchAuthAfterSplitGrantRollback(Map<String,Object> job,Map<String,Object> record,
            Map<String,Object> baseline,Map<String,Object> live,Runnable lease) {
        if(!Set.of("GRANT","REVOKE").contains(job.get("kind")) || !"APPLIED".equals(record.get("state"))
                || !(n.wasm+n.connection.authPlugin).equals(record.get("resource_path")) || baseline==null || live==null
                || !Objects.equals(n.uid(live),record.get("applied_uid"))
                || !n.digest(baseline).equals(record.get("baseline_digest")))return false;
        var target=decoded(record,"encrypted_target");
        if(!n.digest(target).equals(record.get("desired_digest")))return false;
        String cap=job.get("capability_id").toString();
        var snapshot=decode(n.catalog.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=? AND capability_id=?",
                String.class,job.get("revision_id"),cap));
        var mounts=new HashSet<String>();
        for(var iface:snapshot.interfaces()){
            if(!NativeModelFailoverPublication.eligible(iface))continue;
            String stable=n.stable(iface),p=path(stable);
            var rows=n.catalog.db.queryForList("""
                SELECT * FROM capability_native_step WHERE job_id=? AND sequence_id>?
                  AND step_key=? AND resource_path=? AND state='COMPENSATED'
                  AND resource_uid IS NOT NULL AND resource_uid=applied_uid AND resource_uid=restored_uid
                  AND native_ai_receipt_version IS NOT NULL
                """,job.get("id"),record.get("sequence_id"),"stable:"+iface.interfaceId(),p);
            if(rows.isEmpty())continue;
            var row=rows.getFirst();
            lease.run();
            var route=read(p);
            if(!Objects.equals(n.uid(route),row.get("restored_uid")) || !n.digest(route).equals(row.get("baseline_digest")))return false;
            n.owned(route,cap);
            mounts.add(stable);
        }
        return authAfterSplitGrantRollback(baseline,target,live,mounts);
    }

    static boolean authAfterSplitGrantRollback(Map<String,Object> baseline,Map<String,Object> target,
            Map<String,Object> live,Set<String> restoredMounts){
        if(restoredMounts.isEmpty() || restoredMounts.stream().anyMatch(name->!runtimeName(name)))return false;
        var meta=map(target.get("metadata"));
        Object uid=meta.get("uid");
        if(uid==null)return false;
        for(var document:List.of(baseline,live)){
            var actual=map(document.get("metadata"));
            if(!Objects.equals(uid,actual.get("uid")) || !map(meta.get("labels")).equals(map(actual.get("labels")))
                    || !map(meta.get("annotations")).equals(map(actual.get("annotations"))))return false;
        }
        var before=NativeSharedRouteRules.select(baseline,restoredMounts);
        var forward=NativeSharedRouteRules.select(target,restoredMounts);
        if(before.size()!=restoredMounts.size() || forward.size()!=restoredMounts.size()
                || before.stream().anyMatch(rule->!singletonAiRule(rule)) || forward.stream().anyMatch(rule->!singletonAiRule(rule)))return false;
        var spec=new LinkedHashMap<>(map(target.get("spec")));
        if(!(spec.get("matchRules") instanceof List<?> rules) || !disjointIngressScopes(rules))return false;
        var expected=new ArrayList<Object>(rules);
        expected.removeAll(forward);expected.addAll(before);
        spec.put("matchRules",expected);
        return otherAuthUnchanged(Map.of("uid",uid,"spec",spec),Map.of("uid",uid,"spec",map(live.get("spec"))));
    }

    static boolean authAfterFormalRerankRollback(Map<String,Object> target,Map<String,Object> live,String uid,Set<String> deleted){
        if(deleted.stream().anyMatch(name->!runtimeName(name)||!name.startsWith("ai-route-market-model-")))return false;
        var before=map(target.get("metadata"));var after=map(live.get("metadata"));
        for(String key:List.of("labels","annotations"))
            if(!map(before.get(key)).equals(map(after.get(key))))return false;
        return authAfterExactRouteRollback(target,live,uid,deleted);
    }

    static boolean authAfterPreviewRollback(Map<String,Object> target,Map<String,Object> live,String uid,Set<String> deleted){
        if(deleted.stream().anyMatch(name->!runtimeName(name)||!name.startsWith("ai-route-market-probe-")))return false;
        return authAfterExactRouteRollback(target,live,uid,deleted);
    }
    private static boolean authAfterExactRouteRollback(Map<String,Object> target,Map<String,Object> live,String uid,Set<String> deleted){
        if(uid==null || deleted.isEmpty())return false;
        var spec=new LinkedHashMap<>(map(target.get("spec")));
        if(!(spec.get("matchRules") instanceof List<?> rules) || !disjointIngressScopes(rules))return false;
        var removed=NativeSharedRouteRules.select(target,deleted);
        if(removed.size()!=deleted.size() || removed.stream().anyMatch(rule->!singletonAiRule(rule))
                || !NativeSharedRouteRules.select(live,deleted).isEmpty())return false;
        spec.put("matchRules",rules.stream().filter(rule->!removed.contains(rule)).toList());
        return otherAuthUnchanged(Map.of("uid",uid,"spec",spec),Map.of("uid",uid,"spec",map(live.get("spec"))));
    }

    static Set<String> deletedRoutes(CapabilityNativeAdapter n,Map<String,Object> job){
        return n.catalog.db.queryForList("""
            SELECT resource_path FROM capability_native_step
            WHERE job_id=? AND resource_path LIKE '/market/native-ai-routes/%' AND state='APPLIED'
              AND resource_uid IS NOT NULL AND applied_uid IS NULL
            """,job.get("id")).stream().map(r->mount(logical(r.get("resource_path").toString()))).collect(java.util.stream.Collectors.toSet());
    }

    private List<Map<String,Object>> authResources() {
        try {
            return inventory.list(n.wasm.substring(0,n.wasm.length()-1)).stream().filter(x->Objects.toString(map(x.get("metadata")).get("name"),"").contains("key-auth")).toList();
        } catch(InterruptedException e) { Thread.currentThread().interrupt(); throw unavailable(); }
        catch(Exception e) { throw unavailable(); }
    }

    private static void verifyMount(Map<String,Object> spec,Map<String,Object> route) {
        var annotations=map(map(route.get("metadata")).get("annotations"));
        var rules=(List<?>)map(route.get("spec")).getOrDefault("rules",List.of());
        var predicate=map(spec.get("pathPredicate"));
        if(!"true".equals(annotations.get("higress.io/full-path-regex")) || !"false".equals(annotations.get("higress.io/ignore-path-case"))
                || !Boolean.TRUE.equals(predicate.get("caseSensitive")) || !"PRE".equals(predicate.get("matchType")) || rules.isEmpty())throw conflict();
        for(Object rule:rules) {
            var paths=(List<?>)map(map(rule).get("http")).getOrDefault("paths",List.of());
            if(paths.size()!=1 || !Objects.equals(predicate.get("matchValue"),map(paths.getFirst()).get("path")))throw conflict();
        }
        if(!(spec.get("headerPredicates") instanceof List<?> headers) || headers.stream().map(GatewayInventory::map).noneMatch(
                h->":method".equals(h.get("key")) && "EQUAL".equals(h.get("matchType"))
                && Objects.equals(h.get("matchValue"),annotations.get(NATIVE_METHOD_MATCH)))) throw conflict();
        if(!selectionMatches(spec,annotations))throw conflict();
        if (!matchesDestinations(spec, Objects.toString(annotations.get("higress.io/destination"),""))) throw conflict();
    }

    static boolean matchesDestinations(Map<String,Object> spec, String destination) {
        if (!(spec.get("upstreams") instanceof List<?> upstreams) || upstreams.isEmpty()) return false;
        var expected = new HashMap<String,Integer>();
        for (var item : upstreams) {
            var row = map(item);
            if (!(row.get("provider") instanceof String name) || !(row.get("weight") instanceof Integer weight)
                    || expected.put(NativeAiProviderAccess.source(name)+".dns",weight) != null) return false;
        }
        var actual = new HashMap<String,Integer>();
        var pattern = java.util.regex.Pattern.compile("(?:(\\d{1,3})% )?([a-z0-9.-]+):([0-9]{1,5})");
        for (String line : destination.strip().split("\\R")) {
            var m = pattern.matcher(line.strip());
            if (!m.matches() || (upstreams.size() > 1 && m.group(1) == null)
                    || actual.put(m.group(2),m.group(1)==null?100:Integer.parseInt(m.group(1))) != null) return false;
        }
        return actual.equals(expected);
    }

    static boolean selectionMatches(Map<String,Object> spec, Map<String,Object> annotations) {
        var headers=ConsoleBusinessView.rows(spec.get("headerPredicates"));
        var legacy=headers.stream().filter(h->OperationScope.HEADER.equals(h.get("key"))).toList();
        var models=ConsoleBusinessView.rows(spec.get("modelPredicates"));
        if(!models.isEmpty()) {
            var p=models.getFirst();
            return models.size()==1 && "EQUAL".equals(p.get("matchType"))
                    && p.get("matchValue") instanceof String value && value.equals(annotations.get(NATIVE_MODEL_MATCH))
                    && legacy.isEmpty() && !annotations.containsKey(OperationScope.MATCH_HEADER)
                    && !annotations.containsKey(OperationScope.ANNOTATION);
        }
        return !annotations.containsKey(NATIVE_MODEL_MATCH) && (legacy.isEmpty()
                ? !annotations.containsKey(OperationScope.MATCH_HEADER)
                : legacy.size()==1 && "EQUAL".equals(legacy.getFirst().get("matchType"))
                    && Objects.equals(legacy.getFirst().get("matchValue"),annotations.get(OperationScope.MATCH_HEADER)));
    }

    private String identity(Map<String,Object> value,String kind,String name) {
        var meta=map(value.get("metadata"));
        if(!kind.equals(value.get("kind")) || !name.equals(meta.get("name")) || !n.connection.namespace.equals(meta.get("namespace"))
                || meta.get("deletionTimestamp")!=null || !(meta.get("uid") instanceof String uid) || uid.isBlank()
                || !(meta.get("resourceVersion") instanceof String rv) || !rv.matches("[0-9]+"))throw conflict();
        return uid;
    }
    private static boolean sameVersion(Map<String,Object> meta,Map<String,Object> value) {
        if(value==null)return false;
        var other=map(value.get("metadata"));
        return Objects.equals(meta.get("uid"),other.get("uid")) && Objects.equals(meta.get("resourceVersion"),other.get("resourceVersion"));
    }
    private static String logical(String path) {
        if(!path.startsWith(PATH))throw conflict();
        String name=path.substring(PATH.length());
        if(!runtimeName(mount(name)))throw conflict();
        return name;
    }
    static Map<String,Object> modelPredicate(String model) { return Map.of("matchType","EQUAL","matchValue",model); }
    private static Map<String,Object> predicate(String key,String value) { return Map.of("key",key,"matchType","EQUAL","matchValue",value); }
    private static List<String> nonnull(List<String> values) { return values==null?List.of():values; }
    private static Map<String,Object> body(NativeConsoleClient.Reply reply) { return reply.document().containsKey("data")?map(reply.document().get("data")):reply.document(); }
    static Map<String,Object> normalized(Map<String,Object> declaration) {
        var spec=new LinkedHashMap<>(map(normalize(declaration)));
        spec.remove("version");
        return spec;
    }
    private static Object normalize(Object value) {
        if(value instanceof Map<?,?> source){
            var result=new LinkedHashMap<String,Object>();
            source.forEach((key,raw)->{var clean=normalize(raw);if(clean!=null && !(clean instanceof Collection<?> list && list.isEmpty())
                    && !(clean instanceof Map<?,?> entries && entries.isEmpty()))result.put(key.toString(),clean);});
            return result;
        }
        if(value instanceof List<?> list) return list.stream().map(MarketNativeAiRoute::normalize).toList();
        return value;
    }
    static ApiException conflict() { return new ApiException(409,"NATIVE_AI_ROUTE_CONFLICT","原生 AI 路由声明、实际路由或写入回执不一致，请在 Higress 核对"); }
    private static ApiException unavailable() { return new ApiException(503,"NATIVE_AI_ROUTE_UNAVAILABLE","暂时无法核对原生 AI 路由"); }
}
