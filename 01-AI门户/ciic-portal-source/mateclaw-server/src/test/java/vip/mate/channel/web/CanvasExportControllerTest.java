package vip.mate.channel.web;

import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import vip.mate.tool.document.MarkdownDocxRenderer;
import vip.mate.tool.document.pdf.MarkdownPdfRenderer;
import vip.mate.tool.document.pdf.PdfProperties;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CanvasExportControllerTest {

    private final MarkdownDocxRenderer docx = mock(MarkdownDocxRenderer.class);
    private final MarkdownPdfRenderer pdf = mock(MarkdownPdfRenderer.class);
    private final CanvasExportController controller = new CanvasExportController(docx, pdf);

    @Test
    void exportsWordWithUtf8Filename() throws Exception {
        when(docx.render("# 需求", "A4")).thenReturn(new byte[]{1, 2, 3});

        ResponseEntity<byte[]> response = controller.export(
                new CanvasExportController.CanvasExportRequest("产品需求", "# 需求", "docx"));

        assertArrayEquals(new byte[]{1, 2, 3}, response.getBody());
        assertTrue(response.getHeaders().getContentDisposition().toString().contains(".docx"));
        verify(docx).render("# 需求", "A4");
    }

    @Test
    void exportsPdfWithInProcessRenderer() throws Exception {
        when(pdf.render("# 需求", "A4", PdfProperties.Engine.HTML))
                .thenReturn(new MarkdownPdfRenderer.Result(new byte[]{4, 5}, "html"));

        ResponseEntity<byte[]> response = controller.export(
                new CanvasExportController.CanvasExportRequest("报告", "# 需求", "pdf"));

        assertArrayEquals(new byte[]{4, 5}, response.getBody());
        assertTrue(response.getHeaders().getContentType().toString().contains("application/pdf"));
    }
}
