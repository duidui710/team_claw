package vip.mate.agent.graph.state;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.ToolResponseMessage;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SourceEvidenceLedgerTest {

    @Test
    void repeatedWikiSearchesCanBeOffsetWithoutOverwritingEarlierCitations() {
        ToolResponseMessage.ToolResponse first = new ToolResponseMessage.ToolResponse(
                "c1", "wiki_search_pages",
                "{\"sourceExcerpts\":[{\"index\":1,\"chunkId\":\"a\",\"rawTitle\":\"A.docx\"},"
                        + "{\"index\":2,\"chunkId\":\"b\",\"rawTitle\":\"A.docx\"}]}");
        SourceEvidenceLedger existing = SourceEvidenceLedger.fromToolResponses(List.of(first));

        ToolResponseMessage.ToolResponse second = new ToolResponseMessage.ToolResponse(
                "c2", "wiki_search_pages",
                "{\"sourceExcerpts\":[{\"index\":1,\"chunkId\":\"c\",\"rawTitle\":\"A.docx\"},"
                        + "{\"index\":2,\"chunkId\":\"d\",\"rawTitle\":\"A.docx\"}]}");
        List<ToolResponseMessage.ToolResponse> adjustedResponses =
                SourceEvidenceLedger.offsetWikiResponseIndexes(
                        List.of(second), existing.maxWikiCitationIndex());
        SourceEvidenceLedger adjustedLedger = SourceEvidenceLedger
                .fromToolResponses(adjustedResponses);
        SourceEvidenceLedger merged = existing.merge(adjustedLedger);

        assertTrue(adjustedResponses.getFirst().responseData().contains("\"index\":3"));
        assertTrue(adjustedResponses.getFirst().responseData().contains("\"index\":4"));
        assertEquals(
                java.util.Set.of(1, 2, 3, 4),
                merged.wikiCitations().stream()
                        .map(SourceEvidenceLedger.WikiCitation::index)
                        .collect(java.util.stream.Collectors.toSet()));
    }

    @Test
    void offsetPreservesRawLedgerMetadata() {
        ToolResponseMessage.ToolResponse response = new ToolResponseMessage.ToolResponse(
                "c1", "wiki_search_pages",
                "{\"pages\":[{\"index\":1,\"chunkId\":\"chunk-1\",\"title\":\"制度\","
                        + "\"section\":\"第三十五条\",\"kbId\":\"kb-1\",\"rawId\":\"raw-1\","
                        + "\"slug\":\"rule\",\"citationType\":\"wiki\"}]}");

        SourceEvidenceLedger shifted = SourceEvidenceLedger.fromToolResponses(List.of(response))
                .offsetWikiCitationIndexes(12);

        assertEquals(13, shifted.maxWikiCitationIndex());
        assertEquals(1, shifted.wikiCitations().size());
        SourceEvidenceLedger.WikiCitation citation = shifted.wikiCitations().iterator().next();
        assertEquals(13, citation.index());
        assertEquals("chunk-1", citation.chunkId());
        assertEquals("第三十五条", citation.section());
        assertEquals("raw-1", citation.rawId());
    }

    @Test
    @DisplayName("records successful read_file paths and symbols")
    void recordsReadFileEvidence() {
        String response = """
                {
                  "filePath": "/repo/src/main/java/vip/mate/skill/SkillController.java",
                  "totalLines": 120,
                  "startLine": 1,
                  "endLine": 80,
                  "content": "     1\\tpackage vip.mate.skill;\\n     2\\tpublic class SkillController { }\\n"
                }
                """;

        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "read_file", response)));

        assertTrue(ledger.hasPath("/repo/src/main/java/vip/mate/skill/SkillController.java"));
        assertTrue(ledger.hasSymbol("SkillController"));
        assertFalse(ledger.hasSymbol("SkillServiceImpl"));
    }

    @Test
    @DisplayName("ignores failed read_file responses")
    void ignoresFailedReads() {
        String response = """
                {"filePath": "/repo/Missing.java", "error": true, "message": "not found"}
                """;

        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "read_file", response)));

        assertFalse(ledger.hasPath("/repo/Missing.java"));
        assertTrue(ledger.failedPaths().contains("/repo/Missing.java"));
    }

    @Test
    @DisplayName("validates Java references in final answers against evidence")
    void detectsUnsupportedAnswerReferences() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "execute_shell_command",
                        "src/main/java/vip/mate/skill/SkillController.java\n")));

        SourceEvidenceLedger.Validation validation = ledger.validateAnswer("""
                已确认 SkillController.java 负责接口，但 SkillServiceImpl.java 负责业务。
                """);

        assertFalse(validation.valid());
        assertTrue(validation.unsupportedReferences().contains("SkillServiceImpl.java"));
        assertFalse(validation.unsupportedReferences().contains("SkillController.java"));
    }

    // ====== Regression coverage for the "grep output → ledger" path ======
    // Reviewer point: JAVA_PATH already accepts bare file names, so a P2
    // "add JAVA_FILE_REF to plain text scan" would be redundant. These tests
    // pin that contract so the next person doesn't try the same wrong fix.

    @Test
    @DisplayName("bare .java filename in shell stdout is recorded as both path and symbol")
    void recordsBareFilenameFromShellStdout() {
        // Some greps / find -printf outputs emit just the filename — no path
        // prefix, no `:` line marker. JAVA_PATH still matches because [+]
        // demands ≥1 word/dot/slash chars, which "ObservationNode" satisfies.
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "execute_shell_command",
                        "ObservationNode.java\n")));

        assertTrue(ledger.hasPath("ObservationNode.java"),
                "bare filename must register under sourcePaths");
        assertTrue(ledger.hasSymbol("ObservationNode"),
                "the .java stem must be auto-promoted into sourceSymbols");
    }

    @Test
    @DisplayName("grep -rn output (`path:line:body`) is parsed and the file goes into ledger")
    void recordsGrepDashRnOutput() {
        // Real-world grep -rn output: `relative/path:lineno:matching line`.
        // JAVA_PATH greedy match consumes through the .java suffix and stops
        // at the colon (\\b boundary), so the path portion lands in sourcePaths.
        String grepStdout = """
                src/main/java/vip/mate/agent/graph/node/ObservationNode.java:42:    public class ObservationNode implements NodeAction {
                src/main/java/vip/mate/agent/graph/node/ObservationNode.java:88:        log.info("[Observation]");
                """;
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "execute_shell_command", grepStdout)));

        assertTrue(ledger.hasPath("src/main/java/vip/mate/agent/graph/node/ObservationNode.java"));
        assertTrue(ledger.hasSymbol("ObservationNode"));
        // Critical: an answer citing ObservationNode (no .java suffix) must NOT be
        // flagged as evidence-insufficient on the strength of the grep alone.
        // Use only this one symbol in the answer so the test isolates exactly
        // what we're verifying (other *Node names in the sentence would be
        // counted as separate symbol citations).
        SourceEvidenceLedger.Validation validation = ledger.validateAnswer(
                "ObservationNode 写回观察历史。");
        assertTrue(validation.valid(),
                "Symbol named ObservationNode is supported by the grep evidence; should not be flagged");
    }

    @Test
    @DisplayName("real-task regression: ObservationNode + ToolGuardAuditLogEntity grep evidence supports their citations")
    void regressionForRealTraceUnsupportedRefs() {
        // The exact two unsupported refs from production trace 4b38f04f:
        //   unsupportedReferences=[ObservationNode, ToolGuardAuditLogEntity]
        // If the model had genuinely seen these names in shell results, ledger
        // should have accepted them. This test simulates the grep output that
        // would have appeared in a real run — if it passes, the production
        // miss is NOT a JAVA_PATH parsing bug; root cause must be elsewhere
        // (spill / compact dropping the matching lines before ActionNode
        // builds the ledger).
        String evidence = """
                src/main/java/vip/mate/agent/graph/node/ObservationNode.java
                src/main/java/vip/mate/tool/guard/entity/ToolGuardAuditLogEntity.java
                """;
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "execute_shell_command", evidence)));

        SourceEvidenceLedger.Validation validation = ledger.validateAnswer(
                "工具结果由 ObservationNode 写回，并落库到 ToolGuardAuditLogEntity。");
        assertTrue(validation.valid(),
                "Both citations must be considered supported when their .java files appear in shell output. "
                        + "If this fails, fix JAVA_PATH; if it passes, the production miss is in spill/compact, "
                        + "not in ledger parsing.");
    }

    @Test
    @DisplayName("citing a class with NO matching .java in any tool output is correctly flagged unsupported")
    void unrelatedSymbolInAnswerIsStillFlagged() {
        // Negative control for the regression test above: make sure the
        // 'support' check isn't trivially over-broad — symbols that have no
        // backing evidence at all must still trip evidence_insufficient.
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "execute_shell_command",
                        "ObservationNode.java\n")));

        SourceEvidenceLedger.Validation validation = ledger.validateAnswer(
                "ObservationNode 协作 RandomMadeUpService 完成处理。");
        assertFalse(validation.valid());
        assertTrue(validation.unsupportedReferences().contains("RandomMadeUpService"));
    }

    @Test
    @DisplayName("records wiki semantic chunks as numbered citations")
    void recordsWikiSemanticChunksAsCitations() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_semantic_search", """
                        {
                          "kbId": 7,
                          "query": "install",
                          "matchCount": 2,
                          "chunks": [
                            {"index":1,"chunkId":101,"rawTitle":"Install Guide","section":"Linux","pageNumber":12,"snippet":"Use the package manager."},
                            {"index":2,"chunkId":102,"rawTitle":"FAQ","snippet":"Restart after install."}
                          ]
                        }
                        """)));

        assertTrue(ledger.hasWikiEvidence());
        assertTrue(ledger.hasWikiCitationIndex(1));
        assertTrue(ledger.hasWikiCitationIndex(2));
        assertFalse(ledger.hasWikiCitationIndex(3));
    }

    @Test
    @DisplayName("rejects wiki answers without real numbered citations")
    void rejectsWikiAnswerWithoutRealCitations() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_semantic_search", """
                        {"chunks":[{"index":1,"chunkId":101,"rawTitle":"Install Guide","snippet":"Use the package manager."}]}
                        """)));

        SourceEvidenceLedger.Validation noMarker = ledger.validateAnswer("Use the package manager.");
        assertFalse(noMarker.valid());
        assertTrue(noMarker.unsupportedReferences().contains("missing wiki citation [n]"));

        SourceEvidenceLedger.Validation unsupportedMarker = ledger.validateAnswer("""
                Use the package manager [2].

                来源：
                [2] Install Guide
                """);
        assertFalse(unsupportedMarker.valid());
        assertTrue(unsupportedMarker.unsupportedReferences().contains("wiki citation [2]"));
    }

    @Test
    @DisplayName("requires wiki source table rows to match retrieved source titles")
    void requiresWikiSourceTableToMatchTitles() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_semantic_search", """
                        {"chunks":[{"index":1,"chunkId":101,"rawTitle":"Install Guide","section":"Linux","pageNumber":12,"snippet":"Use the package manager."}]}
                        """)));

        SourceEvidenceLedger.Validation fabricatedTitle = ledger.validateAnswer("""
                Use the package manager [1].

                来源：
                [1] Made Up Manual
                """);
        assertFalse(fabricatedTitle.valid());
        assertTrue(fabricatedTitle.unsupportedReferences().contains("wiki source title for [1]"));

        SourceEvidenceLedger.Validation valid = ledger.validateAnswer("""
                Use the package manager [1].

                来源：
                [1] Install Guide - Linux - page 12
                """);
        assertTrue(valid.valid());
    }

    @Test
    @DisplayName("renders missing wiki source table for cited chunks")
    void rendersWikiSourceTable() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_semantic_search", """
                        {"chunks":[{"index":1,"chunkId":101,"rawTitle":"Install Guide","section":"Linux","pageNumber":12,"snippet":"Use the package manager."}]}
                        """)));

        String rendered = ledger.appendWikiSourceTable("Use the package manager [1].");

        assertTrue(rendered.contains("来源："));
        assertTrue(rendered.contains("[1] Install Guide - Linux - page 12"));
        assertTrue(ledger.validateAnswer(rendered).valid());
    }

    @Test
    @DisplayName("does not append unrelated cited sources from another knowledge base")
    void removesCrossKnowledgeBaseOutlierCitation() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_search_pages", """
                        {"sourceExcerpts":[
                          {"index":1,"citationType":"source","kbId":"42","rawId":"84",
                           "chunkId":"126","rawTitle":"中国国际技术智力合作集团有限公司金融企业管理办法0721.docx","section":"第七条",
                           "snippet":"集团公司负责组织推动对金融企业开展专项检查。"},
                          {"index":6,"citationType":"source","kbId":"99","rawId":"100",
                           "chunkId":"200","rawTitle":"【中英双译】Dietary Guidelines for Americans, 2025-2030.pdf",
                           "section":"片段 1","pageNumber":1,
                           "snippet":"Dietary guidance for Americans."}
                        ]}
                        """)));

        String rendered = ledger.appendWikiSourceTable("""
                对金融企业应加强常态化监管[1]。
                集团公司法务合规与审计部指导出资企业实施[1]。
                集团公司负责组织推动对金融企业开展专项检查[6]。
                """);

        assertTrue(rendered.contains("[1] 中国国际技术智力合作集团有限公司金融企业管理办法0721.docx - 第七条"), rendered);
        assertFalse(rendered.contains("[6]"), rendered);
        assertFalse(rendered.contains("Dietary Guidelines"), rendered);
        assertTrue(ledger.validateAnswer(rendered).valid(), rendered);
    }

    @Test
    @DisplayName("appendAllWikiSources only appends rows for citations actually used in the answer")
    void appendAllWikiSourcesDoesNotDumpUnusedRetrievedSources() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_search_pages", """
                        {"sourceExcerpts":[
                          {"index":1,"citationType":"source","kbId":"42","rawId":"84",
                           "chunkId":"126","rawTitle":"金融企业管理办法.docx","section":"第三十五条",
                           "snippet":"办理离职手续前应检查不得办理情形。"},
                          {"index":6,"citationType":"source","kbId":"99","rawId":"100",
                           "chunkId":"200","rawTitle":"【中英双译】Dietary Guidelines for Americans, 2025-2030.pdf",
                           "section":"片段 1","pageNumber":1,
                           "snippet":"Dietary guidance for Americans."}
                        ]}
                        """)));

        String rendered = ledger.appendAllWikiSources("办理离职手续前应检查不得办理情形[1]。");

        assertTrue(rendered.contains("[1] 金融企业管理办法.docx - 第三十五条"), rendered);
        assertFalse(rendered.contains("[6]"), rendered);
        assertFalse(rendered.contains("Dietary Guidelines"), rendered);
        assertTrue(ledger.validateAnswer(rendered).valid(), rendered);
    }

    @Test
    @DisplayName("repairs a missing citation marker when exactly one wiki source was read")
    void repairsMissingMarkerForSingleWikiSource() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_read_page", """
                        {"title":"Whole Grains","content":"Whole grains retain all parts of the grain."}
                        """)));

        String rendered = ledger.appendWikiSourceTable(
                "Whole grains retain all parts of the grain.\n\n来源：知识库页面《Whole Grains》");

        assertTrue(rendered.contains("来源：知识库页面《Whole Grains》 [1]"));
        assertTrue(rendered.contains("[1] Whole Grains"));
        assertTrue(ledger.validateAnswer(rendered).valid());
    }

    @Test
    @DisplayName("does not append an unrelated single auto-retrieval source")
    void doesNotAppendUnrelatedSingleSource() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_semantic_search", """
                        {"chunks":[{"index":1,"chunkId":101,"rawTitle":"财务管理制度","section":"预算审批","snippet":"A"}]}
                        """)));

        String answer = "法国的首都是巴黎。";
        assertEquals(answer, ledger.appendWikiSourceTable(answer));
    }

    @Test
    @DisplayName("repairs missing markers for several chunks from the same wiki page")
    void repairsMissingMarkersForChunksFromSameWikiPage() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_semantic_search", """
                        {"chunks":[
                          {"index":1,"chunkId":101,"rawTitle":"Whole Grains","section":"Benefits","snippet":"A"},
                          {"index":2,"chunkId":102,"rawTitle":"Whole Grains","section":"Guidance","snippet":"B"}
                        ]}
                        """)));

        String rendered = ledger.appendWikiSourceTable(
                "Summary based on the Whole Grains page.");

        assertTrue(rendered.contains("[1] [2]"));
        assertTrue(rendered.contains("[1] Whole Grains - Benefits"));
        assertTrue(rendered.contains("[2] Whole Grains - Guidance"));
        assertTrue(ledger.validateAnswer(rendered).valid());
    }

    @Test
    @DisplayName("repairs only the explicitly named page when several wiki pages were retrieved")
    void repairsExplicitlyNamedPageAmongMultipleWikiSources() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_semantic_search", """
                        {"chunks":[
                          {"index":1,"chunkId":101,"rawTitle":"Whole Grains","snippet":"A"},
                          {"index":2,"chunkId":102,"rawTitle":"Refined Grains","snippet":"B"}
                        ]}
                        """)));

        String rendered = ledger.appendWikiSourceTable(
                "来源：知识库页面《Whole Grains》");

        assertTrue(rendered.contains("《Whole Grains》 [1]"));
        assertTrue(rendered.contains("[1] Whole Grains"));
        assertFalse(rendered.contains("[2] Refined Grains"));
        assertTrue(ledger.validateAnswer(rendered).valid());
    }

    @Test
    @DisplayName("converts multiple pages named in a markdown source declaration")
    void repairsMultiplePagesNamedInMarkdownSourceDeclaration() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_read_page", """
                        {"kbId":"42","title":"人事管理","slug":"personnel","content":"A"}
                        """),
                new ToolResponseMessage.ToolResponse("c2", "wiki_read_page", """
                        {"kbId":"42","title":"公司治理","slug":"governance","content":"B"}
                        """),
                new ToolResponseMessage.ToolResponse("c3", "wiki_read_page", """
                        {"kbId":"42","title":"监督检查与责任追究","slug":"supervision","content":"C"}
                        """)));

        String rendered = ledger.appendWikiSourceTable("""
                集团公司应加强任命和监督管理。

                **来源**：管理办法（知识库页面：人事管理、公司治理、监督检查与责任追究）
                """);

        assertTrue(rendered.contains("[1] [2] [3]"), rendered);
        assertTrue(rendered.contains("[1] 人事管理 <!--mate-source:type=wiki&kbId=42&slug=personnel-->"));
        assertTrue(rendered.contains("[2] 公司治理 <!--mate-source:type=wiki&kbId=42&slug=governance-->"));
        assertTrue(rendered.contains("[3] 监督检查与责任追究 <!--mate-source:type=wiki&kbId=42&slug=supervision-->"));
        assertTrue(ledger.validateAnswer(rendered).valid());
    }

    @Test
    @DisplayName("turns exact wiki links into numbered clickable page citations")
    void repairsWikiLinksForMultiplePages() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_search_pages", """
                        {"pages":[
                          {"index":4,"citationType":"wiki","kbId":"42","slug":"personnel","title":"人事管理"},
                          {"index":5,"citationType":"wiki","kbId":"42","slug":"compensation","title":"绩效考核与薪酬分配"}
                        ]}
                        """)));

        String rendered = ledger.appendWikiSourceTable(
                "任命规则见[[人事管理]]，薪酬规则见[[绩效考核与薪酬分配|薪酬制度]]。");

        assertTrue(rendered.contains("[[人事管理]] [4]"));
        assertTrue(rendered.contains("[[绩效考核与薪酬分配|薪酬制度]] [5]"));
        assertTrue(rendered.contains("[4] 人事管理 <!--mate-source:type=wiki&kbId=42&slug=personnel-->"));
        assertTrue(rendered.contains("[5] 绩效考核与薪酬分配 <!--mate-source:type=wiki&kbId=42&slug=compensation-->"));
        assertTrue(ledger.validateAnswer(rendered).valid());
    }

    @Test
    @DisplayName("does not guess between same-named wiki pages from different knowledge bases")
    void doesNotRepairAmbiguousWikiLinkAcrossKnowledgeBases() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_search_pages", """
                        {"pages":[
                          {"index":1,"citationType":"wiki","kbId":"42","slug":"personnel","title":"人事管理"},
                          {"index":2,"citationType":"wiki","kbId":"84","slug":"personnel","title":"人事管理"}
                        ]}
                        """)));

        String answer = "规则见[[人事管理]]。";
        String rendered = ledger.appendWikiSourceTable(answer);

        assertEquals(answer, rendered);
        assertFalse(ledger.validateAnswer(rendered).valid());
    }

    @Test
    @DisplayName("wiki page reads retain routing metadata for generated source indexes")
    void readPageRetainsWikiRoutingMetadata() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_read_page", """
                        {"kbId":"42","title":"人事管理","slug":"personnel","content":"..."}
                        """)));

        String rendered = ledger.appendWikiSourceTable("规则见[[人事管理]]。");

        assertTrue(rendered.contains("[[人事管理]] [1]"));
        assertTrue(rendered.contains("<!--mate-source:type=wiki&kbId=42&slug=personnel-->"));
        assertTrue(ledger.validateAnswer(rendered).valid());
    }

    @Test
    @DisplayName("parallel wiki page reads keep distinct citation indexes")
    void parallelReadPagesKeepDistinctCitationIndexes() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_read_page", """
                        {"kbId":"42","title":"人事管理","slug":"personnel","content":"A"}
                        """),
                new ToolResponseMessage.ToolResponse("c2", "wiki_read_page", """
                        {"kbId":"42","title":"监督管理","slug":"supervision","content":"B"}
                        """),
                new ToolResponseMessage.ToolResponse("c3", "wiki_read_page", """
                        {"kbId":"42","title":"离职管理","slug":"departure","content":"C"}
                        """)));

        assertEquals(3, ledger.wikiCitations().size());
        assertEquals(java.util.Set.of(1, 2, 3), ledger.wikiCitations().stream()
                .map(SourceEvidenceLedger.WikiCitation::index)
                .collect(java.util.stream.Collectors.toSet()));
    }

    @Test
    @DisplayName("repairs bare single-bracket wiki page references")
    void repairsBareSingleBracketWikiReferences() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_read_page", """
                        {"kbId":"42","title":"绩效考核与薪酬分配","slug":"compensation","content":"A"}
                        """),
                new ToolResponseMessage.ToolResponse("c2", "wiki_read_page", """
                        {"kbId":"42","title":"监督检查与责任追究","slug":"supervision","content":"B"}
                        """)));

        String rendered = ledger.appendWikiSourceTable(
                "薪酬应合理[绩效考核与薪酬分配]，并加强检查[监督检查与责任追究]。");

        assertTrue(rendered.contains("[绩效考核与薪酬分配] [1]"));
        assertTrue(rendered.contains("[监督检查与责任追究] [2]"));
        assertTrue(rendered.contains("[1] 绩效考核与薪酬分配"));
        assertTrue(rendered.contains("[2] 监督检查与责任追究"));
        assertTrue(ledger.validateAnswer(rendered).valid());
    }

    @Test
    @DisplayName("does not guess citation markers when several wiki sources were retrieved")
    void doesNotRepairMissingMarkerForMultipleWikiSources() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_semantic_search", """
                        {"chunks":[
                          {"index":1,"chunkId":101,"rawTitle":"Guide A","snippet":"A"},
                          {"index":2,"chunkId":102,"rawTitle":"Guide B","snippet":"B"}
                        ]}
                        """)));

        String answer = "Combined answer without numbered citations.";
        String rendered = ledger.appendWikiSourceTable(answer);

        assertEquals(answer, rendered);
        assertFalse(ledger.validateAnswer(rendered).valid());
    }

    @Test
    @DisplayName("normalizes non-canonical source lines to standard format")
    void normalizesNonCanonicalSourceLines() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_semantic_search", """
                        {"chunks":[{"index":1,"chunkId":101,"rawTitle":"Install Guide","section":"Linux","pageNumber":12,"snippet":"Use the package manager."}]}
                        """)));

        String rendered = ledger.appendWikiSourceTable("""
                Use the package manager [1].

                来源：
                [1] Install Guide（参考文档）
                """);

        assertTrue(rendered.contains("[1] Install Guide - Linux - page 12"),
                "non-canonical source line should be normalized: " + rendered);
        assertFalse(rendered.contains("（参考文档）"),
                "non-canonical text must be removed: " + rendered);
        assertTrue(ledger.validateAnswer(rendered).valid());
    }

    @Test
    @DisplayName("canonical source line is left unchanged (idempotent)")
    void canonicalSourceLineUnchanged() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_semantic_search", """
                        {"chunks":[{"index":1,"chunkId":101,"rawTitle":"Install Guide","section":"Linux","pageNumber":12,"snippet":"Use the package manager."}]}
                        """)));

        String canonical = """
                Use the package manager [1].

                来源：
                [1] Install Guide - Linux - page 12
                """;

        String rendered = ledger.appendWikiSourceTable(canonical);
        assertEquals(canonical, rendered);
    }

    @Test
    @DisplayName("source excerpt citations carry hidden preview routing metadata")
    void sourceExcerptCarriesPreviewMetadata() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_search_pages", """
                        {"sourceExcerpts":[{"index":1,"citationType":"source","kbId":"42","rawId":"77","chunkId":"101","rawTitle":"制度.pdf","section":"任免","pageNumber":3,"snippet":"负责人由董事会任免。"}],"pages":[]}
                        """)));

        String rendered = ledger.appendWikiSourceTable("负责人由董事会任免 [1]。");

        assertTrue(rendered.contains("[1] 制度.pdf - 任免 - page 3"));
        assertTrue(rendered.contains("<!--mate-source:type=source&kbId=42&rawId=77&chunkId=101&pageNumber=3-->"));
        assertTrue(ledger.validateAnswer(rendered).valid());
    }

    @Test
    @DisplayName("inserts 来源： header when source lines exist without one")
    void insertsSourceHeaderWhenMissing() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_semantic_search", """
                        {"chunks":[{"index":1,"chunkId":101,"rawTitle":"MAST-Data数据集","section":"","pageNumber":null,"snippet":"..."}]}
                        """)));

        String rendered = ledger.appendWikiSourceTable("""
                根据数据集 [1] 的描述。

                [1] MAST-Data数据集
                """);

        assertTrue(rendered.contains("来源："),
                "来源： header must be present: " + rendered);
        assertTrue(rendered.contains("[1] MAST-Data数据集"),
                "source line content must be preserved: " + rendered);
        assertTrue(ledger.validateAnswer(rendered).valid());
    }

    @Test
    @DisplayName("non-wiki tool JSON with a top-level title does not create wiki citations")
    void nonWikiToolWithTitleDoesNotForceCitations() {
        // getGoalStatus returns a top-level "title" field; it must not be mined as a
        // wiki citation, otherwise a final answer with no [n] markers would be wrongly
        // flagged EVIDENCE_INSUFFICIENT.
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "getGoalStatus", """
                        {"active":true,"goalId":"42","title":"Ship the release","status":"in_progress"}
                        """)));

        assertFalse(ledger.hasWikiEvidence());
        assertTrue(ledger.validateAnswer("The release is on track.").valid());
    }

    @Test
    @DisplayName("automatic wiki context becomes clickable original-file evidence")
    void automaticWikiContextBecomesSourceEvidence() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromWikiRelevantContext("""
                <wiki-relevant>
                ### Source excerpts
                - [1] 来源文件：《金融企业管理办法.pdf》（知识库：制度库，第 12 页，章节：第五十条） <!--mate-source:type=source&title=%E9%87%91%E8%9E%8D%E4%BC%81%E4%B8%9A%E7%AE%A1%E7%90%86%E5%8A%9E%E6%B3%95.pdf&kbId=42&rawId=77&chunkId=101&section=%E7%AC%AC%E4%BA%94%E5%8D%81%E6%9D%A1&pageNumber=12-->
                  <source-excerpt>审计发现的问题线索应及时移交。</source-excerpt>
                </wiki-relevant>
                """);

        assertTrue(ledger.hasWikiCitationIndex(1));
        String rendered = ledger.appendAllWikiSources("办理离职前应核实审计情况。");

        assertTrue(rendered.contains("来源："));
        assertTrue(rendered.contains("[1] 金融企业管理办法.pdf - 第五十条 - page 12"));
        assertTrue(rendered.contains("<!--mate-source:type=source&kbId=42&rawId=77&chunkId=101&pageNumber=12-->"));
        assertTrue(ledger.validateAnswer(rendered).valid());
    }

    @Test
    @DisplayName("normalizes markdown-list source rows into actionable original-file citations")
    void normalizesMarkdownListSourceRowsWithRawIdentity() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_semantic_search", """
                        {"kbId":"42","chunks":[
                          {"index":1,"citationType":"source","kbId":"42","rawId":"84",
                           "chunkId":"126","rawTitle":"Dietary Guidelines.pdf","pageNumber":20,
                           "snippet":"Vegetarians and vegans"}
                        ]}
                        """)));

        String rendered = ledger.appendWikiSourceTable("""
                Conclusion [1].

                Sources:
                - [1] Dietary Guidelines.pdf - page 20
                """);

        assertTrue(rendered.contains("[1] Dietary Guidelines.pdf - page 20 "
                + "<!--mate-source:type=source&kbId=42&rawId=84&chunkId=126&pageNumber=20-->"), rendered);
        assertTrue(ledger.validateAnswer(rendered).valid(), rendered);
    }

    @Test
    @DisplayName("missing numbered source markers can be repaired by appending all wiki sources")
    void repairsMissingWikiMarkersByAppendingSources() {
        SourceEvidenceLedger ledger = SourceEvidenceLedger.fromToolResponses(List.of(
                new ToolResponseMessage.ToolResponse("c1", "wiki_search_pages", """
                        {"sourceExcerpts":[
                          {"index":1,"citationType":"source","kbId":"42","rawId":"84",
                           "chunkId":"126","rawTitle":"金融企业管理办法.docx","section":"第三十五条",
                           "snippet":"办理高级管理人员离职手续前，应重点确认是否存在不得办理离职的情形。"}
                        ]}
                        """)));

        String answer = "根据第三十五条，办理高级管理人员离职手续前，应重点确认是否存在纪律审查、监察调查、违规经营投资问题线索等情形。";
        SourceEvidenceLedger.Validation validation = ledger.validateAnswer(answer);

        assertTrue(ledger.canRepairMissingWikiCitationMarkers(validation));
        String rendered = ledger.appendAllWikiSources(answer);

        assertTrue(rendered.contains("来源："));
        assertTrue(rendered.contains("[1] 金融企业管理办法.docx - 第三十五条"));
        assertTrue(rendered.contains("<!--mate-source:type=source&kbId=42&rawId=84&chunkId=126-->"));
        assertTrue(ledger.validateAnswer(rendered).valid(), rendered);
    }
}
