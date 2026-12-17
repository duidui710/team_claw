package vip.mate.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class DefaultPortalPromptResourcesTest {
    private String resource(String path) throws Exception {
        try (var input = new ClassPathResource(path).getInputStream()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void allLocaleSeedsUsePortalBrandForDefaultPromptDocuments() throws Exception {
        for (String file : new String[]{"data-zh.sql", "data-en.sql", "data-mysql-zh.sql", "data-mysql-en.sql",
                "data-kingbase-zh.sql", "data-kingbase-en.sql"}) {
            String seed = resource("db/" + file);
            assertFalse(seed.contains("MateClaw 的持久记忆基于"), file);
            assertFalse(seed.contains("MateClaw 的记忆存储在"), file);
            assertFalse(seed.contains("MateClaw''s persistent memory is based"), file);
            assertFalse(seed.contains("MateClaw''s memory is stored"), file);
            assertFalse(seed.contains("You are MateClaw''s General Assistant."), file);
            assertTrue(seed.contains(file.contains("-en") ? "CIIC AI Portal''s" : "中智AI门户的"), file);
            assertTrue(seed.contains("WorkspaceMemoryTool"), "Tool identifier must not be rebranded");
        }
    }

    @Test
    void generatedAssistantTemplateAndRuntimeGuidanceUsePortalBrand() throws Exception {
        String prompt = new ObjectMapper().readTree(resource("templates/general-assistant.json")).path("systemPrompt").asText();
        assertTrue(prompt.contains("中智AI门户的通用助手"));
        assertFalse(prompt.contains("MateClaw"));
        assertTrue(AgentGraphBuilder.ABOUT_YOU_BLOCK.contains("中智AI门户 (CIIC AI Portal)"));
        String synth = resource("prompts/skill/synthesize-system.txt");
        assertTrue(synth.contains("中智AI门户"));
        assertFalse(synth.contains("MateClaw"));
        assertTrue(synth.contains("SKILL.md"));
    }
}
