package com.ciic.platform;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;
import static com.ciic.platform.CapabilityModels.*;

@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST",matches="true")
class RequestValidationDatabaseTest {
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path artifacts;
    String validationArtifact()throws Exception {byte[] bytes=java.nio.file.Files.readAllBytes(java.nio.file.Path.of("runtime/platform-request-validation.wasm"));String sha=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));var path=artifacts.resolve(sha+".wasm");java.nio.file.Files.write(path,bytes);return path.toUri().toString();}
    TrialGatewayPreparationDatabaseTest f;
    @BeforeEach void setup(){f=new TrialGatewayPreparationDatabaseTest();f.setup();}
    @Test void immutablePolicyAndNativeScopeRemoveUseExistingJournal()throws Exception{
        var schema=new LinkedHashMap<String,Object>(Map.of("type","object","required",List.of("name"),"properties",Map.of("name",Map.of("type","string","minLength",3))));
        var input=new InterfaceInput("entry","/"+f.cap,CapturePlans.Protocol.HTTP,f.trial,"/echo",new Probe("POST","{\"name\":\"valid\"}",200,true),null,null,null,null,null,new RequestValidation(schema,null));
        var result=f.catalog.createRevision(f.owner,f.cap,4,"validation",List.of(input));String revision=(String)result.get("revisionId");
        schema.put("description","modified after persist");
        var entry=decode(f.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,revision)).interfaces().getFirst();assertFalse(entry.requestValidation().bodySchema().containsKey("description"));
        String operation=(String)f.targets.prepare(f.owner,f.cap,f.iface,f.target,5,"prepare-validation").get("operationId");var job=f.db.queryForMap("SELECT * FROM capability_job WHERE id=?",operation);
        var nativeApi=f.new Native();nativeApi.requestValidationPluginUrl=validationArtifact();var adapter=new RequestValidationNative(nativeApi);adapter.apply(job,entry,()->{});
        var resource=nativeApi.resources.get(nativeApi.wasm+adapter.name(entry));nativeApi.connection.scope(nativeApi.wasm+adapter.name(entry),"GET");nativeApi.connection.validateWrite(nativeApi.wasm+adapter.name(entry),"PUT",encode(resource));
        var spec=nativeApi.map(resource.get("spec"));assertEquals(true,spec.get("defaultConfigDisable"));assertEquals("AUTHN",spec.get("phase"));assertEquals("FAIL_CLOSE",spec.get("failStrategy"));
        var rule=nativeApi.map(((List<?>)spec.get("matchRules")).getFirst());assertEquals(nativeApi.formalNames(entry),rule.get("ingress"));assertEquals(422,nativeApi.map(rule.get("config")).get("rejected_code"));
        adapter.remove(job,entry,()->{});assertFalse(nativeApi.resources.containsKey(nativeApi.wasm+adapter.name(entry)));assertTrue(f.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=? AND state='APPLIED'",Integer.class,operation)>=2);
    }
    @Test void missingOrUnpinnedArtifactCannotWriteAndDisabledRouteIsUntouched(){
        var nativeApi=f.new Native();var adapter=new RequestValidationNative(nativeApi);assertThrows(ApiException.class,adapter::verifyConfiguration);
        nativeApi.requestValidationPluginUrl="http://plugins.internal/plugins/request-validation/latest/plugin.wasm";assertThrows(ApiException.class,adapter::verifyConfiguration);assertEquals(0,nativeApi.writes);
        var job=Map.<String,Object>of("capability_id",f.cap);var entry=decode(f.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",String.class,f.revision)).interfaces().getFirst();adapter.apply(job,entry,()->{});assertEquals(0,nativeApi.writes);
    }
}
