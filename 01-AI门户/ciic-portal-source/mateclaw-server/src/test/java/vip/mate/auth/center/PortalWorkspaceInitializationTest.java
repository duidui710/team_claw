package vip.mate.auth.center;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import vip.mate.agent.binding.repository.AgentSkillBindingMapper;
import vip.mate.agent.binding.repository.AgentToolBindingMapper;
import vip.mate.agent.repository.AgentMapper;
import vip.mate.auth.repository.UserMapper;
import vip.mate.config.MybatisPlusConfig;
import vip.mate.i18n.I18nService;
import vip.mate.skill.repository.SkillMapper;
import vip.mate.wiki.service.WikiKnowledgeBaseService;
import vip.mate.workspace.conversation.repository.ConversationMapper;
import vip.mate.workspace.core.repository.WorkspaceMapper;
import vip.mate.workspace.core.repository.WorkspaceMemberMapper;
import vip.mate.workspace.core.service.WorkspaceService;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Actual portal schema, migrations, mappers and workspace creation. No login/upstream simulation. */
@SpringJUnitConfig(PortalWorkspaceInitializationTest.Config.class)
@TestPropertySource(properties="mateclaw.identity.mode=user-center")
class PortalWorkspaceInitializationTest {
    @Configuration @EnableTransactionManagement
    @MapperScan(basePackageClasses={UserMapper.class,WorkspaceMapper.class,ConversationMapper.class,
            AgentMapper.class,AgentSkillBindingMapper.class,SkillMapper.class})
    @Import(PortalMappings.class)
    static class Config {
        @Bean DriverManagerDataSource dataSource() {
            var ds=new DriverManagerDataSource("jdbc:h2:mem:workspace_center_"+UUID.randomUUID()
                    +";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000","sa","");
            new ResourceDatabasePopulator(new ClassPathResource("db/schema.sql")).execute(ds);
            Flyway.configure().dataSource(ds).locations("classpath:db/migration/h2")
                    .baselineOnMigrate(true).baselineVersion("1").placeholderReplacement(false).load().migrate();
            return ds;
        }
        @Bean JdbcTemplate jdbcTemplate(DriverManagerDataSource ds){return new JdbcTemplate(ds);}
        @Bean DataSourceTransactionManager transactionManager(DriverManagerDataSource ds){return new DataSourceTransactionManager(ds);}
        @Bean org.apache.ibatis.session.SqlSessionFactory sqlSessionFactory(DriverManagerDataSource ds) throws Exception {
            var factory=new MybatisSqlSessionFactoryBean();factory.setDataSource(ds);
            var config=new MybatisConfiguration();config.setMapUnderscoreToCamelCase(true);factory.setConfiguration(config);
            factory.setGlobalConfig(new GlobalConfig().setMetaObjectHandler(new MybatisPlusConfig()));return factory.getObject();
        }
        @Bean WorkspaceService workspaces(WorkspaceMapper spaces,WorkspaceMemberMapper members,
                ConversationMapper conversations,AgentMapper agents,AgentSkillBindingMapper skills,
                AgentToolBindingMapper tools,SkillMapper catalogue) {
            var i18n=mock(I18nService.class);when(i18n.msg("cron.tasks_conversation.title")).thenReturn("Scheduled Tasks");
            // KB deletion and message localisation are outside this creation path.
            return new WorkspaceService(spaces,members,conversations,agents,skills,tools,catalogue,
                    mock(WikiKnowledgeBaseService.class),i18n);
        }
    }
    @Autowired JdbcTemplate jdbc;@Autowired PortalMappings mappings;
    final List<String> tables=List.of("mate_user","mate_workspace","mate_workspace_member",
            "mate_conversation","mate_agent","mate_agent_tool","mate_agent_skill");
    List<Long> counts(){return tables.stream().map(table->jdbc.queryForObject("SELECT count(*) FROM "+table,Long.class)).toList();}

    @Test void passwordlessUserAndActualWorkspaceRollbackThenConcurrentRetry() throws Exception {
        String subject=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO mate_center_identity(center_user_id) VALUES (?)",subject);
        var before=counts();
        // Fail late, after the actual user, workspace, membership, tasks and agent
        // inserts. This proves all of them share the mapping transaction.
        jdbc.execute("ALTER TABLE mate_agent_tool ADD CONSTRAINT test_fail_tool CHECK(tool_name <> 'ReadFileTool')");
        try {
            assertThatThrownBy(()->mappings.login(subject,"Actual workspace fixture"))
                    .hasStackTraceContaining("test_fail_tool");
            assertThat(counts()).isEqualTo(before);
            assertThat(jdbc.queryForObject("SELECT user_id FROM mate_center_identity WHERE center_user_id=?",Long.class,subject)).isNull();
            assertThat(jdbc.queryForObject("SELECT initialized FROM mate_center_identity WHERE center_user_id=?",Boolean.class,subject)).isFalse();
        } finally {jdbc.execute("ALTER TABLE mate_agent_tool DROP CONSTRAINT test_fail_tool");}
        long user;
        try(var pool=Executors.newFixedThreadPool(8)) {
            var calls=new java.util.ArrayList<java.util.concurrent.Future<Long>>();
            for(int i=0;i<8;i++)calls.add(pool.submit(()->mappings.login(subject,"Actual workspace fixture").getId()));
            var ids=new java.util.HashSet<Long>();for(var call:calls)ids.add(call.get(30,TimeUnit.SECONDS));
            assertThat(ids).hasSize(1);user=ids.iterator().next();
        }
        var actual=jdbc.queryForMap("SELECT role,password,enabled FROM mate_user WHERE id=?",user);
        assertThat(actual.get("role")).isEqualTo("user");assertThat(actual.get("password")).isNull();assertThat(actual.get("enabled")).isEqualTo(true);
        Long space=jdbc.queryForObject("SELECT id FROM mate_workspace WHERE owner_id=?",Long.class,user);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mate_workspace_member WHERE workspace_id=? AND user_id=? AND role='owner'",Integer.class,space,user)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mate_conversation WHERE workspace_id=? AND conversation_id=?",Integer.class,space,"tasks_"+space)).isEqualTo(1);
        Long agent=jdbc.queryForObject("SELECT id FROM mate_agent WHERE workspace_id=? AND creator_user_id=?",Long.class,space,user);
        assertThat(jdbc.queryForList("SELECT tool_name FROM mate_agent_tool WHERE agent_id=?",String.class,agent)).contains("ReadFileTool");
        assertThat(jdbc.queryForObject("SELECT initialized FROM mate_center_identity WHERE center_user_id=?",Boolean.class,subject)).isTrue();
        var after=counts();
        assertThat(mappings.login(subject,"Renamed upstream display").getId()).isEqualTo(user);
        assertThat(counts()).isEqualTo(after);
    }
}
