package vip.mate.mdm;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import javax.sql.DataSource;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringJUnitConfig(MdmHttpIntegrationTest.Config.class)
@WebAppConfiguration
@TestPropertySource(properties = {"mateclaw.mdm.enabled=true",
        "mateclaw.mdm.api-key=12345678901234567890123456789012"})
class MdmHttpIntegrationTest {
    @Configuration
    @EnableWebMvc
    @EnableWebSecurity
    @Import({MdmController.class, MdmSecurityConfiguration.class})
    static class Config {
        @Bean DataSource dataSource() {
            var ds = new DriverManagerDataSource("jdbc:h2:mem:mdm_http;DB_CLOSE_DELAY=-1", "sa", "");
            var populator = new ResourceDatabasePopulator();
            populator.addScript(new ClassPathResource("db/migration/h2/V179__mdm_source_snapshots.sql"));
            populator.addScript(new ClassPathResource("db/migration/h2/V188__mdm_batch_log.sql"));
            populator.addScript(new org.springframework.core.io.ByteArrayResource("""
                CREATE TABLE mate_user (
                    id BIGINT NOT NULL PRIMARY KEY,
                    username VARCHAR(64) NOT NULL UNIQUE,
                    password VARCHAR(200) NOT NULL,
                    nickname VARCHAR(64),
                    avatar VARCHAR(256),
                    email VARCHAR(128),
                    role VARCHAR(32) NOT NULL DEFAULT 'user',
                    org_code VARCHAR(100),
                    mdm_person_code VARCHAR(128) UNIQUE,
                    must_change_password BOOLEAN NOT NULL DEFAULT FALSE,
                    token_version BIGINT NOT NULL DEFAULT 0,
                    enabled BOOLEAN NOT NULL DEFAULT TRUE,
                    create_time TIMESTAMP NOT NULL,
                    update_time TIMESTAMP NOT NULL,
                    deleted INT NOT NULL DEFAULT 0
                );
                CREATE TABLE mate_workspace (
                    id BIGINT NOT NULL PRIMARY KEY,
                    name VARCHAR(128) NOT NULL,
                    slug VARCHAR(64) NOT NULL,
                    description VARCHAR(256),
                    owner_id BIGINT,
                    org_code VARCHAR(100),
                    settings_json TEXT,
                    base_path VARCHAR(512),
                    create_time TIMESTAMP NOT NULL,
                    update_time TIMESTAMP NOT NULL,
                    deleted INT NOT NULL DEFAULT 0
                );
                CREATE TABLE mate_workspace_member (
                    id BIGINT NOT NULL PRIMARY KEY,
                    workspace_id BIGINT NOT NULL,
                    user_id BIGINT NOT NULL,
                    role VARCHAR(32) NOT NULL,
                    create_time TIMESTAMP NOT NULL,
                    update_time TIMESTAMP NOT NULL,
                    deleted INT NOT NULL DEFAULT 0,
                    UNIQUE(workspace_id, user_id)
                );
                """.getBytes()));
            populator.execute(ds);
            return ds;
        }
        @Bean MdmIngestionService service(DataSource ds) {
            var jdbc = new JdbcTemplate(ds);
            jdbc.execute("CREATE TABLE mate_auth_session(id VARCHAR(36) PRIMARY KEY,user_id BIGINT,expires_at BIGINT,revoked BOOLEAN)");
            return new MdmIngestionService(jdbc, new DataSourceTransactionManager(ds), new vip.mate.auth.service.AuthSessionStore(jdbc));
        }
    }
    @Autowired WebApplicationContext context;
    private MockMvc mvc;
    @BeforeEach void setup() { mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(context.getBean("springSecurityFilterChain", jakarta.servlet.Filter.class)).build(); }
    @Test void noApiKeyCannotWrite() throws Exception {
        mvc.perform(post("/api/v1/integrations/mdm/persons").contentType("application/json").content("{}"))
                .andExpect(status().isUnauthorized());
    }
    @Test void authorizedMalformedEnvelopeReturnsBadRequest() throws Exception {
        mvc.perform(post("/api/v1/integrations/mdm/persons")
                .header("X-MDM-API-Key", "12345678901234567890123456789012")
                .contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest());
    }
    @Test void authorizedSnapshotReturnsSupplierResponseWithoutRWrapper() throws Exception {
        mvc.perform(post("/api/v1/integrations/mdm/organizations")
                .header("X-MDM-API-Key", "12345678901234567890123456789012")
                .contentType("application/json").content("""
                {"batchId":"http-batch","items":[{"pkId":"http-item","zzjgzsj":{
                    "CODE":"000001","VERSION":1,"name":"公司","management_unit":null,
                    "org_dimensions":"管理","sys_status":"QYZT-QY","cn_simple_name":null,
                    "management_order":null,"virtual_institution":null,"company":null
                }}]}
                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.batchId").value("http-batch"))
                .andExpect(jsonPath("$.overallStatus").value("1"))
                .andExpect(jsonPath("$.items[0].pkId").value("http-item"))
                .andExpect(jsonPath("$.items[0].status").value("1"));
    }
}
