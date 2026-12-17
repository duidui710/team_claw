package vip.mate.tool.document;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.nio.charset.StandardCharsets;
import static org.assertj.core.api.Assertions.*;

class SafeFileResponseTest {
    @ParameterizedTest
    @CsvSource({"evil.html,text/html", "evil.svg,image/svg+xml", "evil.xhtml,application/xhtml+xml", "fake.png,image/png", "evil.xml,text/xml"})
    void activeContentAndForgedImagesAlwaysDownload(String filename, String mime) {
        var headers = SafeFileResponse.headers(filename, mime, "<html>inert audit fixture</html>".getBytes(StandardCharsets.UTF_8));
        assertThat(headers.getContentDisposition().isAttachment()).isTrue();
        assertThat(headers.getContentType().toString()).isEqualTo("application/octet-stream");
        assertThat(headers.getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(headers.getFirst("Content-Security-Policy")).contains("sandbox", "default-src 'none'");
        assertThat(headers.getCacheControl()).contains("private", "no-store");
    }
    @Test void verifiedRasterCanPreviewWithoutTrustingClaimedMime() {
        byte[] png = {(byte)137,80,78,71,13,10,26,10};
        var headers = SafeFileResponse.headers("cover.png", "text/html", png);
        assertThat(headers.getContentDisposition().isInline()).isTrue();
        assertThat(headers.getContentType().toString()).isEqualTo("image/png");
    }
    @Test void ordinaryOfficeDownloadKeepsItsFormatAndUnicodeName() {
        var headers = SafeFileResponse.headers("部门报告.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", new byte[]{1});
        assertThat(headers.getContentDisposition().isAttachment()).isTrue();
        assertThat(headers.getContentDisposition().getFilename()).isEqualTo("部门报告.docx");
    }
    @Test void filenameCannotInjectResponseHeaders() {
        var headers = SafeFileResponse.headers("a\r\nInjected: x.html", "text/html", new byte[0]);
        assertThat(headers.getFirst("Content-Disposition")).doesNotContain("\r", "\n");
    }
}
