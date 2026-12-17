package vip.mate.workspace.document.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.HandlerMapping;
import vip.mate.common.result.R;
import vip.mate.exception.MateClawException;
import vip.mate.memory.identity.MemoryOwnerResolver;
import vip.mate.workspace.core.annotation.RequireWorkspaceRole;
import vip.mate.workspace.document.WorkspaceFileService;
import vip.mate.workspace.document.WorkspaceMemoryArchiveService;
import vip.mate.workspace.document.model.WorkspaceFileEntity;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 工作区文件管理接口
 *
 * @author MateClaw Team
 */
@Tag(name = "工作区文件管理")
@RestController
@RequestMapping("/api/v1/agents/{agentId}/workspace")
@RequiredArgsConstructor
public class WorkspaceFileController {

    private final WorkspaceFileService workspaceFileService;
    private final WorkspaceMemoryArchiveService memoryArchiveService;
    private final MemoryOwnerResolver memoryOwnerResolver;

    /**
     * 列出 Agent 的所有工作区文件（不含内容）
     */
    @Operation(summary = "列出工作区文件")
    @RequireWorkspaceRole("viewer")
    @GetMapping("/files")
    public R<List<WorkspaceFileEntity>> listFiles(@PathVariable Long agentId) {
        // Config-editor surface: shared (TEAM/GLOBAL) files only. Per-owner
        // PERSONAL memory rows are never exposed or managed through this REST API.
        return R.ok(workspaceFileService.listVisibleFiles(agentId, null));
    }

    /**
     * List the authenticated web user's PERSONAL memory only. The owner key is
     * always derived server-side and is intentionally omitted from the response.
     */
    @Operation(summary = "列出当前用户的个人记忆文件")
    @RequireWorkspaceRole("viewer")
    @GetMapping("/personal-memory/files")
    public R<List<PersonalMemoryFileView>> listPersonalMemoryFiles(
            @PathVariable Long agentId,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            Authentication authentication) {
        String ownerKey = personalOwner(authentication, workspaceId);
        return R.ok(workspaceFileService.listPersonalFiles(agentId, ownerKey).stream()
                .map(PersonalMemoryFileView::from)
                .toList());
    }

    /** Java-call compatibility for integrations compiled before workspace scoping. */
    public R<List<PersonalMemoryFileView>> listPersonalMemoryFiles(
            Long agentId, Authentication authentication) {
        String ownerKey = globalPersonalOwner(authentication);
        return R.ok(workspaceFileService.listPersonalFiles(agentId, ownerKey).stream()
                .map(PersonalMemoryFileView::from)
                .toList());
    }

    /**
     * Read one PERSONAL memory file for the authenticated web user. There is no
     * shared fallback, so this endpoint can never make a TEAM file appear to be
     * the user's own memory.
     */
    @Operation(summary = "读取当前用户的个人记忆文件")
    @RequireWorkspaceRole("viewer")
    @GetMapping("/personal-memory/files/**")
    public R<PersonalMemoryFileView> getPersonalMemoryFile(
            @PathVariable Long agentId,
            HttpServletRequest request,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            Authentication authentication) {
        String filename = extractFilename(request, "/workspace/personal-memory/files/");
        WorkspaceFileEntity file = workspaceFileService.getMemoryFile(
                agentId, filename, personalOwner(authentication, workspaceId));
        if (file == null) {
            return R.fail("个人记忆文件不存在: " + filename);
        }
        return R.ok(PersonalMemoryFileView.from(file));
    }

    @Operation(summary = "保存当前用户在当前工作区的个人记忆文件")
    @RequireWorkspaceRole("viewer")
    @PutMapping("/personal-memory/files/**")
    public R<PersonalMemoryFileView> savePersonalMemoryFile(
            @PathVariable Long agentId,
            HttpServletRequest request,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            Authentication authentication,
            @RequestBody SaveFileRequest body) {
        String filename = extractFilename(request, "/workspace/personal-memory/files/");
        WorkspaceFileEntity file = workspaceFileService.saveMemoryFile(
                agentId, filename, body.getContent(), personalOwner(authentication, workspaceId));
        return R.ok(PersonalMemoryFileView.from(file));
    }

    @Operation(summary = "列出当前用户的跨工作区个人记忆文件")
    @RequireWorkspaceRole("viewer")
    @GetMapping("/global-memory/files")
    public R<List<PersonalMemoryFileView>> listGlobalMemoryFiles(
            @PathVariable Long agentId,
            Authentication authentication) {
        String ownerKey = globalPersonalOwner(authentication);
        return R.ok(workspaceFileService.listPersonalFiles(agentId, ownerKey).stream()
                .map(PersonalMemoryFileView::from)
                .toList());
    }

    @Operation(summary = "读取当前用户的跨工作区个人记忆文件")
    @RequireWorkspaceRole("viewer")
    @GetMapping("/global-memory/files/**")
    public R<PersonalMemoryFileView> getGlobalMemoryFile(
            @PathVariable Long agentId,
            HttpServletRequest request,
            Authentication authentication) {
        String filename = extractFilename(request, "/workspace/global-memory/files/");
        WorkspaceFileEntity file = workspaceFileService.getMemoryFile(
                agentId, filename, globalPersonalOwner(authentication));
        if (file == null) {
            return R.fail("全局个人记忆文件不存在: " + filename);
        }
        return R.ok(PersonalMemoryFileView.from(file));
    }

    @Operation(summary = "保存当前用户的跨工作区个人记忆文件")
    @RequireWorkspaceRole("viewer")
    @PutMapping("/global-memory/files/**")
    public R<PersonalMemoryFileView> saveGlobalMemoryFile(
            @PathVariable Long agentId,
            HttpServletRequest request,
            Authentication authentication,
            @RequestBody SaveFileRequest body) {
        String filename = extractFilename(request, "/workspace/global-memory/files/");
        WorkspaceFileEntity file = workspaceFileService.saveMemoryFile(
                agentId, filename, body.getContent(), globalPersonalOwner(authentication));
        return R.ok(PersonalMemoryFileView.from(file));
    }

    @Operation(summary = "列出当前工作区共享记忆文件")
    @RequireWorkspaceRole("viewer")
    @GetMapping("/shared-memory/files")
    public R<List<PersonalMemoryFileView>> listWorkspaceSharedMemoryFiles(
            @PathVariable Long agentId,
            @RequestHeader("X-Workspace-Id") Long workspaceId) {
        return R.ok(workspaceFileService.listWorkspaceSharedFiles(agentId, workspaceId).stream()
                .map(PersonalMemoryFileView::from)
                .toList());
    }

    @Operation(summary = "读取当前工作区共享记忆文件")
    @RequireWorkspaceRole("viewer")
    @GetMapping("/shared-memory/files/**")
    public R<PersonalMemoryFileView> getWorkspaceSharedMemoryFile(
            @PathVariable Long agentId,
            @RequestHeader("X-Workspace-Id") Long workspaceId,
            HttpServletRequest request) {
        String filename = extractFilename(request, "/workspace/shared-memory/files/");
        WorkspaceFileEntity file =
                workspaceFileService.getWorkspaceSharedFile(agentId, workspaceId, filename);
        if (file == null) {
            return R.fail("工作区共享记忆文件不存在: " + filename);
        }
        return R.ok(PersonalMemoryFileView.from(file));
    }

    @Operation(summary = "保存当前工作区共享记忆文件")
    @RequireWorkspaceRole("admin")
    @PutMapping("/shared-memory/files/**")
    public R<PersonalMemoryFileView> saveWorkspaceSharedMemoryFile(
            @PathVariable Long agentId,
            @RequestHeader("X-Workspace-Id") Long workspaceId,
            HttpServletRequest request,
            @RequestBody SaveFileRequest body) {
        String filename = extractFilename(request, "/workspace/shared-memory/files/");
        WorkspaceFileEntity file = workspaceFileService.saveWorkspaceSharedFile(
                agentId, workspaceId, filename, body.getContent());
        return R.ok(PersonalMemoryFileView.from(file));
    }

    /**
     * 读取单个文件内容（支持子目录，如 memory/2026-04-03.md）
     */
    @Operation(summary = "读取工作区文件")
    @RequireWorkspaceRole("viewer")
    @GetMapping("/files/**")
    public R<WorkspaceFileEntity> getFile(@PathVariable Long agentId, HttpServletRequest request) {
        String filename = extractFilename(request);
        WorkspaceFileEntity file = workspaceFileService.getFile(agentId, filename);
        if (file == null) {
            return R.fail("文件不存在: " + filename);
        }
        return R.ok(file);
    }

    /**
     * 创建或更新文件（支持子目录）
     */
    @Operation(summary = "保存工作区文件")
    @RequireWorkspaceRole("admin")
    @PutMapping("/files/**")
    public R<WorkspaceFileEntity> saveFile(@PathVariable Long agentId,
                                           HttpServletRequest httpRequest,
                                           @RequestBody SaveFileRequest body) {
        String filename = extractFilename(httpRequest);
        return R.ok(workspaceFileService.saveFile(agentId, filename, body.getContent()));
    }

    /**
     * 删除文件（支持子目录）
     */
    @Operation(summary = "删除工作区文件")
    @RequireWorkspaceRole("admin")
    @DeleteMapping("/files/**")
    public R<Void> deleteFile(@PathVariable Long agentId, HttpServletRequest request) {
        String filename = extractFilename(request);
        workspaceFileService.deleteFile(agentId, filename);
        return R.ok();
    }

    /**
     * 从请求路径中提取 /files/ 之后的文件名部分（支持含 / 的子目录路径）
     */
    private String extractFilename(HttpServletRequest request) {
        return extractFilename(request, "/workspace/files/");
    }

    private String extractFilename(HttpServletRequest request, String marker) {
        String fullPath = (String) request.getAttribute(HandlerMapping.PATH_WITHIN_HANDLER_MAPPING_ATTRIBUTE);
        int filesIdx = fullPath.indexOf(marker);
        if (filesIdx < 0) {
            throw new MateClawException(400, "无效的工作区文件路径");
        }
        return fullPath.substring(filesIdx + marker.length());
    }

    private String personalOwner(Authentication authentication, Long workspaceId) {
        return memoryOwnerResolver.resolveWebUser(authenticatedUsername(authentication), workspaceId);
    }

    private String globalPersonalOwner(Authentication authentication) {
        return memoryOwnerResolver.resolveWebUser(authenticatedUsername(authentication));
    }

    private String authenticatedUsername(Authentication authentication) {
        if (authentication == null || authentication.getName() == null
                || authentication.getName().isBlank()) {
            throw new MateClawException(401, "请先登录");
        }
        String username = authentication.getName();
        if (MemoryOwnerResolver.SYSTEM_OWNER.equals(username)) {
            throw new MateClawException(401, "无法识别当前用户");
        }
        return username;
    }

    /**
     * 获取启用的系统提示文件列表（有序）
     */
    @Operation(summary = "获取系统提示文件列表")
    @RequireWorkspaceRole("viewer")
    @GetMapping("/prompt-files")
    public R<List<String>> getPromptFiles(@PathVariable Long agentId) {
        return R.ok(workspaceFileService.getPromptFiles(agentId));
    }

    /**
     * 设置启用的系统提示文件列表（有序）
     */
    @Operation(summary = "设置系统提示文件列表")
    @RequireWorkspaceRole("admin")
    @PutMapping("/prompt-files")
    public R<Void> setPromptFiles(@PathVariable Long agentId,
                                   @RequestBody PromptFilesRequest request) {
        workspaceFileService.setPromptFiles(agentId, request.getFiles());
        return R.ok();
    }

    // ==================== Memory snapshot export / import ====================

    /**
     * Build a ZIP snapshot of the agent's memory files for download.
     * Viewers can take backups; modifying the snapshot requires member or
     * above on the import endpoints below.
     */
    @Operation(summary = "导出 Agent 记忆快照（ZIP）")
    @GetMapping(value = "/memory/export", produces = "application/zip")
    @RequireWorkspaceRole("viewer")
    public ResponseEntity<byte[]> exportMemory(
            @PathVariable Long agentId,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        byte[] body = memoryArchiveService.export(agentId, workspaceId);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/zip"))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"memory-agent-" + agentId + ".zip\"")
                .body(body);
    }

    /**
     * Dry-run an import: classify every entry as create / update (with old
     * vs new size + hash) / skip (with reason). Required so the UI can show
     * the diff before the user commits.
     */
    @Operation(summary = "预览导入 Agent 记忆快照（不写入）")
    @PostMapping(value = "/memory/import/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequireWorkspaceRole("admin")
    public R<WorkspaceMemoryArchiveService.ImportPreview> previewImportMemory(
            @PathVariable Long agentId,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            @RequestPart("file") MultipartFile file) {
        return R.ok(memoryArchiveService.previewImport(agentId, workspaceId, readBytes(file)));
    }

    /**
     * Commit the import. Atomic — all whitelisted entries succeed or the
     * transaction rolls back. Out-of-whitelist entries are silently skipped
     * (their count is in the response payload).
     */
    @Operation(summary = "导入 Agent 记忆快照（写入）")
    @PostMapping(value = "/memory/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequireWorkspaceRole("admin")
    public R<WorkspaceMemoryArchiveService.ImportResult> importMemory(
            @PathVariable Long agentId,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            @RequestPart("file") MultipartFile file) {
        return R.ok(memoryArchiveService.apply(agentId, workspaceId, readBytes(file)));
    }

    private static byte[] readBytes(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new MateClawException(400, "Missing or empty upload file");
        }
        // Pre-check on the compressed wire size — bomb defence in the service
        // catches "1 KB compressed → 1 GB decompressed" amplification, but
        // does nothing about a legitimate 100 MB compressed upload (Spring's
        // multipart.max-file-size allows that) materialising on heap before
        // we ever start decompressing. A real memory bundle compresses to a
        // few MB; rejecting > MAX_TOTAL_BYTES compressed loses nothing real.
        if (file.getSize() > WorkspaceMemoryArchiveService.MAX_TOTAL_BYTES) {
            throw new MateClawException(400,
                    "Upload exceeds size limit (> " + WorkspaceMemoryArchiveService.MAX_TOTAL_BYTES + " bytes compressed)");
        }
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new MateClawException(400, "Failed to read upload: " + e.getMessage());
        }
    }

    @Data
    static class SaveFileRequest {
        private String content;
    }

    @Data
    static class PromptFilesRequest {
        private List<String> files;
    }

    public record PersonalMemoryFileView(
            String filename,
            Long fileSize,
            Boolean enabled,
            String scope,
            LocalDateTime updateTime,
            String content) {
        static PersonalMemoryFileView from(WorkspaceFileEntity file) {
            return new PersonalMemoryFileView(
                    file.getFilename(),
                    file.getFileSize(),
                    file.getEnabled(),
                    file.getScope(),
                    file.getUpdateTime(),
                    file.getContent());
        }
    }
}
