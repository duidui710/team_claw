package vip.mate.auth.center;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import static org.assertj.core.api.Assertions.assertThat;

class PortalDirectoryProjectorTest {
    JdbcTemplate jdbc; PortalDirectoryProjector projector; ObjectMapper json=new ObjectMapper();
    @BeforeEach void setup(){
        var ds=new DriverManagerDataSource("jdbc:h2:mem:projector_"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        var schema="""
                CREATE TABLE mate_user(id BIGINT PRIMARY KEY,username VARCHAR(64) UNIQUE,password VARCHAR(200) NOT NULL,nickname VARCHAR(64),email VARCHAR(128),role VARCHAR(32),org_code VARCHAR(100),enabled BOOLEAN,create_time TIMESTAMP,update_time TIMESTAMP,deleted INT);
                CREATE TABLE mate_workspace(id BIGINT PRIMARY KEY,name VARCHAR(128),slug VARCHAR(128) UNIQUE,owner_id BIGINT,org_code VARCHAR(100),create_time TIMESTAMP,update_time TIMESTAMP,deleted INT);
                CREATE TABLE mate_workspace_member(id BIGINT PRIMARY KEY,workspace_id BIGINT,user_id BIGINT,role VARCHAR(32),create_time TIMESTAMP,update_time TIMESTAMP,deleted INT,UNIQUE(workspace_id,user_id));
                CREATE TABLE mate_personal_access_token(id BIGINT PRIMARY KEY);
                """;
        new ResourceDatabasePopulator(new ByteArrayResource(schema.getBytes()),new ClassPathResource("db/migration/h2/V185__user_center_client.sql"),new ClassPathResource("db/migration/h2/V186__center_directory_consumer.sql"),new ClassPathResource("db/migration/h2/V191__organization_category.sql")).execute(ds);
        jdbc=new JdbcTemplate(ds);projector=new PortalDirectoryProjector(jdbc,json);
    }
    @Test void projectsDirectoryAndMovesMembershipOnCompanyChange() throws Exception {
        jdbc.update("INSERT INTO mate_user(id,username,password,role,enabled,deleted) VALUES (1,'iam.zhang','fixture','admin',true,0)");
        String orgA=UUID.randomUUID().toString(),orgB=UUID.randomUUID().toString(),user=UUID.randomUUID().toString();
        save("ORG",orgA,1,"{\"id\":\"%s\",\"sourceSystem\":\"mdm:ciic\",\"code\":\"A\",\"name\":\"甲公司\",\"active\":true,\"deleted\":false}".formatted(orgA));
        save("ORG",orgB,1,"{\"id\":\"%s\",\"sourceSystem\":\"mdm:ciic\",\"code\":\"B\",\"name\":\"乙公司\",\"active\":true,\"deleted\":false}".formatted(orgB));
        save("USER",user,1,"{\"id\":\"%s\",\"sourceSystem\":\"mdm:ciic\",\"personCode\":\"P1\",\"loginName\":\"iam.zhang\",\"displayName\":\"张三\",\"companyCode\":\"A\",\"active\":true,\"effective\":true,\"deleted\":false}".formatted(user));
        projector.projectAll();
        assertThat(jdbc.queryForObject("SELECT org_code FROM mate_user WHERE username='iam.zhang'",String.class)).isEqualTo("A");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mate_workspace_member WHERE deleted=0",Integer.class)).isEqualTo(1);
        save("USER",user,2,"{\"id\":\"%s\",\"sourceSystem\":\"mdm:ciic\",\"personCode\":\"P1\",\"loginName\":\"iam.zhang\",\"displayName\":\"张三\",\"companyCode\":\"B\",\"active\":true,\"effective\":true,\"deleted\":false}".formatted(user));
        projector.projectAll();
        assertThat(jdbc.queryForObject("SELECT org_code FROM mate_user WHERE username='iam.zhang'",String.class)).isEqualTo("B");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mate_workspace_member m JOIN mate_workspace w ON w.id=m.workspace_id WHERE w.org_code='A' AND m.deleted=1",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mate_workspace_member m JOIN mate_workspace w ON w.id=m.workspace_id WHERE w.org_code='B' AND m.deleted=0",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT initialized FROM mate_center_identity WHERE center_user_id=?",Boolean.class,user)).isTrue();
    }
    @Test void reusedAccountKeepsOriginalMappingAndGivesNewPersonIndependentOrdinaryUser() throws Exception {
        String old=UUID.randomUUID().toString(), current=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO mate_user(id,username,password,role,enabled,deleted) VALUES (1,'reuse','fixture','admin',true,0)");
        save("USER",old,1,person(old,true));
        projector.projectAll();
        assertThat(jdbc.queryForObject("SELECT user_id FROM mate_center_identity WHERE center_user_id=?",Long.class,old)).isEqualTo(1);
        // New-person update can arrive before old-person retirement.
        save("USER",current,1,person(current,true));
        projector.projectAll();
        long newId=jdbc.queryForObject("SELECT user_id FROM mate_center_identity WHERE center_user_id=?",Long.class,current);
        assertThat(newId).isNotEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT role FROM mate_user WHERE id=?",String.class,newId)).isEqualTo("user");
        save("USER",old,2,person(old,false));
        projector.projectAll();
        projector.projectAll();
        assertThat(jdbc.queryForObject("SELECT enabled FROM mate_user WHERE id=1",Boolean.class)).isFalse();
        assertThat(jdbc.queryForObject("SELECT role FROM mate_user WHERE id=1",String.class)).isEqualTo("admin");
        assertThat(jdbc.queryForObject("SELECT enabled FROM mate_user WHERE id=?",Boolean.class,newId)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mate_user",Integer.class)).isEqualTo(2);
    }
    @Test void ambiguousLegacyAccountIsPreservedAndBothDirectoryOrdersStayIndependent() throws Exception {
        String a=UUID.randomUUID().toString(),b=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO mate_user(id,username,password,role,enabled,deleted) VALUES (1,'reuse','fixture','admin',true,0)");
        save("USER",a,1,person(a,false));
        save("USER",b,1,person(b,true));
        projector.projectAll();
        assertThat(jdbc.queryForObject("SELECT user_id FROM mate_center_identity WHERE center_user_id=?",Long.class,b)).isNotEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mate_center_identity WHERE user_id=1",Integer.class)).isZero();
    }
    @Test void categoryChangesPreserveWorkspaceIdAndExistingMembers() throws Exception {
        String org=UUID.randomUUID().toString();
        String payload="{\"id\":\"%s\",\"sourceSystem\":\"mdm:ciic\",\"code\":\"A\",\"name\":\"Org\",\"active\":true,\"orgCategory\":\"%s\"}";
        save("ORG",org,1,payload.formatted(org,"01"));
        projector.projectAll();
        long id=jdbc.queryForObject("SELECT id FROM mate_workspace WHERE org_code='A'",Long.class);
        save("ORG",org,2,payload.formatted(org,"02"));
        projector.projectAll();
        assertThat(jdbc.queryForObject("SELECT id FROM mate_workspace WHERE org_code='A'",Long.class)).isEqualTo(id);
        assertThat(jdbc.queryForObject("SELECT org_category FROM mate_workspace WHERE id=?",String.class,id)).isEqualTo("02");
    }
    @Test void sameVersionCategoryEventUpdatesExistingWorkspaceAndReplayIsIdempotent() throws Exception {
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/h2/V189__center_directory_cursor_rename.sql"))
                .execute(jdbc.getDataSource());
        String orgId = UUID.randomUUID().toString(), event = UUID.randomUUID().toString();
        var payload = new java.util.HashMap<String,Object>();
        payload.put("id", orgId); payload.put("sourceSystem", "mdm:ciic"); payload.put("code", "A");
        payload.put("name", "Organization"); payload.put("active", true); payload.put("deleted", false); payload.put("version", 6);
        save("ORG", orgId, 6, json.writeValueAsString(payload));
        projector.projectAll();
        long workspace = jdbc.queryForObject("SELECT id FROM mate_workspace WHERE org_code='A'", Long.class);
        jdbc.update("UPDATE mate_center_sync_state SET sync_cursor='1:10' WHERE id=1");
        var client = org.mockito.Mockito.mock(vip.mate.identityclient.IdentityClient.class);
        var revocations = org.mockito.Mockito.mock(PortalCredentialRevocations.class);
        payload.put("orgCategory", "01");
        org.mockito.Mockito.when(client.organizations()).thenReturn(java.util.List.of(payload));
        org.mockito.Mockito.when(client.changes(org.mockito.ArgumentMatchers.anyString())).thenReturn(json.readTree("""
                {"nextCursor":"1:11","records":[{"eventId":"%s","cursor":11,"entityType":"ORG","entityId":"%s","entityVersion":6,"changeType":"UPDATED"}]}
                """.formatted(event, orgId)));
        var consumer = new PortalDirectoryConsumer(jdbc, client, json,
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()), revocations, projector, true);
        consumer.synchronizeOnce();
        consumer.synchronizeOnce();
        assertThat(jdbc.queryForObject("SELECT id FROM mate_workspace WHERE org_code='A'", Long.class)).isEqualTo(workspace);
        assertThat(jdbc.queryForObject("SELECT org_category FROM mate_workspace WHERE id=?", String.class, workspace)).isEqualTo("01");
        assertThat(jdbc.queryForObject("SELECT version FROM mate_center_directory WHERE id=?", Long.class, orgId)).isEqualTo(6);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mate_center_consumed_event", Integer.class)).isEqualTo(1);
        assertThat(consumer.status().get("sync_cursor")).isEqualTo("1:11");
    }
    private String person(String id,boolean active) {
        return "{\"id\":\"%s\",\"sourceSystem\":\"mdm:ciic\",\"personCode\":\"%s\",\"loginName\":\"reuse\",\"displayName\":\"Fixture\",\"companyCode\":\"A\",\"active\":%s,\"effective\":%s,\"deleted\":%s}"
                .formatted(id,id,active,active,!active);
    }
    private void save(String kind,String id,long version,String payload){jdbc.update("MERGE INTO mate_center_directory(kind,id,version,payload) KEY(kind,id) VALUES (?,?,?,?)",kind,id,version,payload);}

    @Test void explicitDenialSurvivesReplayAndManualAccountsNeedNoCache() throws Exception {
        String id=UUID.randomUUID().toString(),manual=UUID.randomUUID().toString();
        save("USER",id,1,person(id,true));
        jdbc.update("INSERT INTO mate_center_identity(center_user_id,admitted,initialized) VALUES (?,false,false)",id);
        projector.projectAll();
        projector.projectAll();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mate_user",Integer.class)).isZero();
        jdbc.update("INSERT INTO mate_user(id,username,password,role,enabled,deleted) VALUES (2131266853629652993,'fixture','fixture','user',true,0)");
        jdbc.update("INSERT INTO mate_center_identity(center_user_id,user_id,admitted,initialized) VALUES (?,2131266853629652993,true,true)",manual);
        var rows=json.createArrayNode();
        rows.addObject().put("id",id);
        rows.addObject().put("id",manual);
        new PortalMdmController(null,jdbc,"").enrich(rows,true);
        assertThat(rows.get(0).path("admitted").asBoolean(true)).isFalse();
        assertThat(rows.get(0).path("cached").asBoolean()).isTrue();
        assertThat(rows.get(1).path("cached").asBoolean(true)).isFalse();
        assertThat(rows.get(1).path("user_id").textValue()).isEqualTo("2131266853629652993");
        assertThat(rows.get(1).path("initialized").asBoolean()).isTrue();
    }
}
