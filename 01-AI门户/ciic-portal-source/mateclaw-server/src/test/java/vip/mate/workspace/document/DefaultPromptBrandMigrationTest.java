package vip.mate.workspace.document;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class DefaultPromptBrandMigrationTest {
    @ParameterizedTest
    @ValueSource(strings = {"h2", "mysql", "postgres", "kingbase"})
    void updatesKnownDefaultsWithoutOverwritingPersonalOrCustomContent(String dialect) throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:brand-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE mate_workspace_file(id BIGINT PRIMARY KEY, filename VARCHAR(100), content CLOB, file_size BIGINT, scope VARCHAR(16), owner_key VARCHAR(100), enabled BOOLEAN, deleted INT, update_time TIMESTAMP)");
        jdbc.execute("CREATE TABLE mate_agent(id BIGINT PRIMARY KEY, name VARCHAR(100), system_prompt CLOB, deleted INT, update_time TIMESTAMP)");
        String cn = "## Memory\nMateClaw 的持久记忆基于数据库工作区文件。\n用户补充：请保持原有格式，接口名 WorkspaceMemoryTool 不变。";
        String en = "MateClaw's memory is stored in database workspace files.\nCustom appendix remains.";
        for (int id = 1; id <= 5; id++) {
            jdbc.update("INSERT INTO mate_workspace_file VALUES(?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP)", id,
                    id == 3 ? "MEMORY.md" : "AGENTS.md", id == 5 ? en : cn, 1L,
                    id == 2 ? "PERSONAL" : "TEAM", id == 2 ? "user:8" : id == 4 ? "workspace:8" : "", false, 0);
        }
        jdbc.update("INSERT INTO mate_agent VALUES(1,'General Assistant',?,0,CURRENT_TIMESTAMP)",
                "You are MateClaw's General Assistant. Keep my added rules.");
        jdbc.update("INSERT INTO mate_agent VALUES(2,'通用助手',?,0,CURRENT_TIMESTAMP)", "自定义角色：请分析 MateClaw 仓库，不要改动这段说明。");
        jdbc.update("INSERT INTO mate_agent VALUES(3,'通用助手',?,0,CURRENT_TIMESTAMP)", "你是中智Ai门户的通用助手。保留我的补充规则。");
        var script = new ClassPathResource("db/migration/" + dialect + "/V176__rebrand_default_prompt_documents.sql");
        try (var connection = ds.getConnection()) {
            ScriptUtils.executeSqlScript(connection, script);
            ScriptUtils.executeSqlScript(connection, script); // idempotence
        }
        String updated = jdbc.queryForObject("SELECT content FROM mate_workspace_file WHERE id=1", String.class);
        assertEquals(cn.replace("MateClaw 的持久记忆", "中智AI门户的持久记忆"), updated);
        assertEquals(updated.getBytes(StandardCharsets.UTF_8).length,
                jdbc.queryForObject("SELECT file_size FROM mate_workspace_file WHERE id=1", Long.class).longValue());
        assertFalse(jdbc.queryForObject("SELECT enabled FROM mate_workspace_file WHERE id=1", Boolean.class));
        for (int id : new int[]{2, 3, 4})
            assertEquals(cn, jdbc.queryForObject("SELECT content FROM mate_workspace_file WHERE id=?", String.class, id));
        assertEquals(en.replace("MateClaw's", "CIIC AI Portal's"),
                jdbc.queryForObject("SELECT content FROM mate_workspace_file WHERE id=5", String.class));
        assertEquals("You are CIIC AI Portal's General Assistant. Keep my added rules.",
                jdbc.queryForObject("SELECT system_prompt FROM mate_agent WHERE id=1", String.class));
        assertEquals("自定义角色：请分析 MateClaw 仓库，不要改动这段说明。",
                jdbc.queryForObject("SELECT system_prompt FROM mate_agent WHERE id=2", String.class));
        assertEquals("你是中智AI门户的通用助手。保留我的补充规则。",
                jdbc.queryForObject("SELECT system_prompt FROM mate_agent WHERE id=3", String.class));
        assertEquals(5, jdbc.queryForObject("SELECT COUNT(*) FROM mate_workspace_file", Integer.class));
    }
}
