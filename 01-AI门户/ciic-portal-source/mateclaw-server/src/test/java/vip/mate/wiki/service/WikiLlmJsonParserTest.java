package vip.mate.wiki.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WikiLlmJsonParserTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void repairsUnescapedQuotesInsideChineseProse() {
        String response = """
                {
                  "create": [{
                    "slug": "新设并购与退出",
                    "title": "新设并购与退出",
                    "summary": "项目应履行集团公司"三重一大"决策程序并纳入年度计划。",
                    "page_type": "process"
                  }],
                  "update": []
                }
                """;

        JsonNode parsed = WikiLlmJsonParser.parse(mapper, response);

        assertNotNull(parsed);
        assertEquals("项目应履行集团公司\"三重一大\"决策程序并纳入年度计划。",
                parsed.path("create").get(0).path("summary").asText());
    }

    @Test
    void repairsMissingCommaBetweenPrettyPrintedFields() {
        String response = """
                {
                  "create": [{
                    "slug": "人事管理",
                    "title": "人事管理",
                    "summary": "董事和高级管理人员任职管理。"
                    "page_type": "process"
                  }],
                  "update": []
                }
                """;

        JsonNode parsed = WikiLlmJsonParser.parse(mapper, response);

        assertNotNull(parsed);
        assertEquals("process", parsed.path("create").get(0).path("page_type").asText());
    }

    @Test
    void extractsFencedJsonWithPreambleAndTrailingComma() {
        String response = """
                以下是结果：
                ```json
                {
                  "create": [],
                  "update": ["风险管理",],
                }
                ```
                """;

        JsonNode parsed = WikiLlmJsonParser.parse(mapper, response);

        assertNotNull(parsed);
        assertEquals("风险管理", parsed.path("update").get(0).asText());
    }

    @Test
    void preservesAlreadyValidEscapedJson() {
        String response = """
                {"create":[{"summary":"落实\\"三重一大\\"制度"}],"update":[]}
                """;

        JsonNode parsed = WikiLlmJsonParser.parse(mapper, response);

        assertNotNull(parsed);
        assertEquals("落实\"三重一大\"制度",
                parsed.path("create").get(0).path("summary").asText());
    }
}
