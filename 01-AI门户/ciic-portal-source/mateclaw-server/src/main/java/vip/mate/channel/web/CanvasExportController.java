package vip.mate.channel.web;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import vip.mate.tool.document.FilenameSanitizer;
import vip.mate.tool.document.MarkdownDocxRenderer;
import vip.mate.tool.document.pdf.MarkdownPdfRenderer;
import vip.mate.tool.document.pdf.PdfProperties;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.PAYLOAD_TOO_LARGE;

/** Export an in-app Canvas document without creating a workspace file. */
@RestController
@RequestMapping("/api/v1/chat/canvas")
@RequiredArgsConstructor
public class CanvasExportController {

    private static final int MAX_MARKDOWN_CHARS = 1_000_000;
    private final MarkdownDocxRenderer docxRenderer;
    private final MarkdownPdfRenderer pdfRenderer;

    public record CanvasExportRequest(String title, String markdown, String format) {}

    @PostMapping("/export")
    public ResponseEntity<byte[]> export(@RequestBody CanvasExportRequest request) throws Exception {
        if (request == null || request.markdown() == null || request.markdown().isBlank()) {
            throw new ResponseStatusException(BAD_REQUEST, "Canvas document is empty");
        }
        if (request.markdown().length() > MAX_MARKDOWN_CHARS) {
            throw new ResponseStatusException(PAYLOAD_TOO_LARGE, "Canvas document is too large");
        }

        String format = request.format() == null ? "" : request.format().trim().toLowerCase(Locale.ROOT);
        byte[] bytes;
        String extension;
        String mimeType;
        switch (format) {
            case "docx", "word" -> {
                extension = ".docx";
                mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
                bytes = docxRenderer.render(request.markdown(), "A4");
            }
            case "pdf" -> {
                extension = ".pdf";
                mimeType = "application/pdf";
                bytes = pdfRenderer.render(request.markdown(), "A4", PdfProperties.Engine.HTML).bytes();
            }
            default -> throw new ResponseStatusException(BAD_REQUEST, "Unsupported Canvas export format");
        }

        String baseName = FilenameSanitizer.sanitize(request.title(), "Canvas 文档", extension);
        String filename = baseName + extension;
        String encoded = URLEncoder.encode(filename, StandardCharsets.UTF_8).replace("+", "%20");
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(mimeType));
        headers.setContentLength(bytes.length);
        headers.add(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"canvas" + extension + "\"; filename*=UTF-8''" + encoded);
        return ResponseEntity.ok().headers(headers).body(bytes);
    }
}
