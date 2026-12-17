package vip.mate.tool.document;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import vip.mate.exception.MateClawException;
import java.util.Map;

/** Authenticated owner-only downloads. Native IM uploads read the cache internally. */
@Tag(name = "Generated Files")
@RestController
@RequestMapping("/api/v1/files/generated")
@RequiredArgsConstructor
public class GeneratedFileController {
    private final GeneratedFileCache cache;
    private final GeneratedFileAccessService accessService;
    @Operation(summary = "Download a generated file owned by the current account")
    @GetMapping("/{id}")
    public ResponseEntity<?> download(@PathVariable String id,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated())
            throw new MateClawException(401, "Authentication required");
        var entry = cache.get(id).orElse(null);
        if (entry == null) return ResponseEntity.status(404).body(Map.of("error", "File not found or expired"));
        accessService.requireDownload(entry, authentication.getName(), workspaceId != null ? workspaceId : 1L);
        var headers = SafeFileResponse.headers(entry.filename(), entry.mimeType(), entry.bytes());
        headers.setContentLength(entry.bytes().length);
        return ResponseEntity.ok().headers(headers).body(entry.bytes());
    }
}
