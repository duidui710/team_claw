package vip.mate.tool.builtin;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

class DocumentExtractToolDocxExtractionTest {

    @TempDir
    Path tempDir;

    @Test
    void extractsWordTextWithoutLeakingWordprocessingMarkup() throws Exception {
        Path docx = tempDir.resolve("clauses.docx");
        writeDocx(docx);

        JSONObject result = JSONUtil.parseObj(
                new DocumentExtractTool().extractTrustedDocument(docx.toString(), null));

        assertThat(result.getBool("success", false)).isTrue();
        assertThat(result.getStr("text"))
                .contains("第十五条 前置条款")
                .contains("第三十五条 离职管理条款")
                .doesNotContain("<w:")
                .doesNotContain("textAlignment");
    }

    private static void writeDocx(Path target) throws Exception {
        String contentTypes = """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                </Types>""";
        String relationships = """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
                </Relationships>""";
        String documentXml = """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body>
                    <w:p><w:pPr><w:textAlignment w:val="auto"/></w:pPr><w:r><w:t>第十五条 前置条款</w:t></w:r></w:p>
                    <w:p><w:pPr><w:textAlignment w:val="auto"/></w:pPr><w:r><w:t>第三十五条 离职管理条款</w:t></w:r></w:p>
                  </w:body>
                </w:document>""";
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(target))) {
            writeEntry(zip, "[Content_Types].xml", contentTypes);
            writeEntry(zip, "_rels/.rels", relationships);
            writeEntry(zip, "word/document.xml", documentXml);
        }
    }

    private static void writeEntry(ZipOutputStream zip, String name, String content) throws Exception {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}
