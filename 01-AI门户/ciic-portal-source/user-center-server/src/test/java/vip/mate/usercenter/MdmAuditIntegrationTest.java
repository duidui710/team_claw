package vip.mate.usercenter;

import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class MdmAuditIntegrationTest {
    static final TestDatabaseSupport.Handle DB = TestDatabaseSupport.database("mdm_audit");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", DB::url);
        r.add("spring.datasource.username", DB::username);
        r.add("spring.datasource.password", DB::password);
        r.add("spring.flyway.locations", TestDatabaseSupport::migrationLocation);
        r.add("user-center.encryption-key", () -> Base64.getEncoder().encodeToString(new byte[32]));
        r.add("user-center.bootstrap-admin", () -> "fixture-admin");
        r.add("user-center.bootstrap-password", () -> "fixture-password-" + UUID.randomUUID());
        r.add("user-center.mdm.enabled", () -> "true");
        r.add("user-center.mdm.require-api-key", () -> "false");
        r.add("user-center.mdm.require-version", () -> "false");
        r.add("user-center.company.enabled", () -> "false");
        r.add("PORTAL_MDM_AUDIT_SECRET", () -> "fixture-client-secret-with-sufficient-length");
        for (String key : new String[]{"UC_PORTAL_CLIENT_SECRET", "UC_PORTAL_DIRECTORY_SECRET", "UC_SAMPLE_CLIENT_SECRET", "UC_SAMPLE_DIRECTORY_SECRET"})
            r.add(key, () -> "fixture-client-secret-with-sufficient-length");
    }
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;

    private static final String BASE = "/api/v1/directory/mdm/";
    private String bearer(String id, String scope) throws Exception {
        String body = mvc.perform(post("/oauth2/token").with(
                org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic(
                        id,"fixture-client-secret-with-sufficient-length"))
                .param("grant_type","client_credentials").param("scope",scope))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return "Bearer "+new com.fasterxml.jackson.databind.ObjectMapper().readTree(body).get("access_token").asText();
    }
    private org.springframework.test.web.servlet.ResultActions query(String path,String auth) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(BASE+path).header("Authorization",auth));
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named="mdm.volume",matches="true")
    void syntheticDirectory() throws Exception {
        String auth=bearer("portal-mdm-audit","mdm.audit.read");
        try {
            for(int start=0;start<20000;start+=500) {
                var args = new java.util.ArrayList<Object[]>();
                for (int i=start;i<start+500;i++) {
                    args.add(new Object[]{UUID.randomUUID().toString(),"PERF-"+i,"fixture-"+i,"演示人员"+i});
                }
                jdbc.batchUpdate("INSERT INTO uc_user(id,source_system,person_code,login_name,display_name,category,active,source_version) VALUES (?,'mdm:ciic',?,?,?,'EMPLOYEE',true,1)",args);
            }
            for (String path:java.util.List.of("persons?page=50","persons?q=fixture-12001","persons?issue=conflict","summary")) {
                long start=System.nanoTime();
                var result=query(path,auth).andExpect(status().isOk());
                if (path.contains("page")) result.andExpect(jsonPath("$.rows.length()").value(20));
                if (path.contains("q=")) result.andExpect(jsonPath("$.rows[0].person_code").value("PERF-12001"));
                System.out.println("MDM fixture 20000 "+path+" "+((System.nanoTime()-start)/1000000)+" ms");
            }
            System.out.println("MDM explain "+jdbc.queryForList("EXPLAIN SELECT id FROM uc_user WHERE source_system='mdm:ciic' ORDER BY person_code,id LIMIT 20 OFFSET 980"));
        } finally {
            jdbc.update("DELETE FROM uc_user WHERE source_system='mdm:ciic' AND person_code LIKE 'PERF-%'");
        }
    }

    @Test void isolatedReadOnlyScopeAndEvidence() throws Exception {
        query("summary",bearer("portal-directory","directory.read")).andExpect(status().isForbidden());
        String auth = bearer("portal-mdm-audit","mdm.audit.read");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/directory/users")
                .header("Authorization",auth)).andExpect(status().isForbidden());
        query("summary",auth).andExpect(status().isOk()).andExpect(jsonPath("$.employees").value(0));
        for(int i=0;i<4;i++) {
            String id=UUID.randomUUID().toString();
            jdbc.update("INSERT INTO uc_user(id,source_system,person_code,login_name,display_name,category,active,source_version) VALUES (?,'mdm:ciic',?,?,?,? ,?,4)",
                    id,"a"+i,i==3?"audit_test":"same","Test",i==3?"TEST":"EMPLOYEE",i!=0);
            if(i==3) {
                jdbc.update("INSERT INTO uc_external_identity(provider,identity_domain,external_id,user_id) VALUES ('company','iam','private',?)",id);
                jdbc.update("INSERT INTO uc_user_org(user_id,source_system,company_code) VALUES (?,'mdm:ciic','missing')",id);
            }
        }
        query("summary",auth).andExpect(jsonPath("$.employees").value(3)).andExpect(jsonPath("$.tests").value(1));
        query("persons?q=audit_test",auth).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.rows[0].iam_bound").exists()).andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("private"))));
        query("persons?issue=conflict",auth).andExpect(jsonPath("$.total").value(2));
        jdbc.update("UPDATE uc_user SET active=false WHERE person_code='a1'");
        query("persons?issue=conflict",auth).andExpect(jsonPath("$.total").value(0));
        query("persons?issue=missing",auth).andExpect(jsonPath("$.total").value(1));
        query("persons?size=101",auth).andExpect(status().isBadRequest());
        query("organizations?group=roots",auth).andExpect(jsonPath("$.total").value(0));
        for(var id:java.util.List.of("r1","r2")) {
            jdbc.update("INSERT INTO uc_mdm_receipt(request_id,batch_id,kind,item_count,http_status,overall_status,results_json) VALUES (?,'batch','PERSON',3,200,'0',?)",id, """
                [{"pkId":"p","status":"0","message":"Different content for the same source version","sourceRecords":[{"CODE":"a0","VERSION":"4"}]},
                {"pkId":"q","status":"0","message":"private","sourceRecords":[{"CODE":"a1","VERSION":"3"}]},
                {"pkId":"r","status":"0","message":"private"}]
                """);
        }
        query("receipts?batch=batch&from=2020-01-01",auth).andExpect(jsonPath("$.total").value(2));
        query("receipts/r1",auth).andExpect(jsonPath("$.rows[0].evidence").value("PENDING"))
                .andExpect(jsonPath("$.rows[1].evidence").value("SUPERSEDED"))
                .andExpect(jsonPath("$.rows[2].evidence").value("PENDING"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("private"))));
    }
}
