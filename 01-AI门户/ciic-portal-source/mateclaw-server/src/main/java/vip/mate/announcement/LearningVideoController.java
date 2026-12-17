package vip.mate.announcement;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import vip.mate.common.result.R;
import vip.mate.exception.MateClawException;
import vip.mate.workspace.core.annotation.RequireGlobalAdmin;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Locale;

@RestController
@RequestMapping("/api/v1/learning-videos")
@RequiredArgsConstructor
public class LearningVideoController {
    private final LearningVideoService videos;
    private final PortalMediaStorage storage;
    private final LearningVideoAccess access;

    @Value("${mateclaw.learning-videos.secure-cookie:${mateclaw.announcements.secure-cookie:true}}")
    private boolean secureCookie;

    @GetMapping
    public R<List<LearningVideoService.View>> list(@RequestParam(defaultValue = "0") int page) {
        return R.ok(videos.list(false, page));
    }

    @GetMapping("/admin")
    @RequireGlobalAdmin
    public R<List<LearningVideoService.View>> admin(@RequestParam(defaultValue = "0") int page) {
        return R.ok(videos.list(true, page));
    }

    @GetMapping("/admin/existing")
    @RequireGlobalAdmin
    public R<List<String>> existing() { return R.ok(access.files()); }

    @PostMapping(path = "/admin", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequireGlobalAdmin
    public R<LearningVideoService.View> create(@RequestParam String title,
            @RequestParam(required = false) String description, @RequestParam(required = false) String existing,
            @RequestPart(required = false) MultipartFile cover) {
        return R.ok(videos.save(null, title, description, cover, existing));
    }

    @PutMapping(path = "/admin/{id}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequireGlobalAdmin
    public R<LearningVideoService.View> edit(@PathVariable Long id, @RequestParam String title,
            @RequestParam(required = false) String description, @RequestParam(required = false) String existing,
            @RequestPart(required = false) MultipartFile cover) {
        return R.ok(videos.save(id, title, description, cover, existing));
    }

    // Streaming the request directly keeps large videos out of heap and does
    // not increase the global multipart limit for unrelated upload endpoints.
    @PutMapping(path = "/admin/{id}/video", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    @RequireGlobalAdmin
    public R<LearningVideoService.View> upload(@PathVariable Long id, HttpServletRequest request) {
        try (var stream = request.getInputStream()) {
            return R.ok(videos.upload(id, stream, request.getContentLengthLong()));
        } catch (IOException e) {
            throw new MateClawException(503, "视频上传未完成，请重试");
        }
    }

    @GetMapping("/{id}/cover")
    public ResponseEntity<Resource> cover(@PathVariable Long id) {
        return storage.imageResponse(videos.get(id, false).getCoverPath());
    }

    @GetMapping("/admin/{id}/cover")
    @RequireGlobalAdmin
    public ResponseEntity<Resource> draftCover(@PathVariable Long id) {
        return storage.imageResponse(videos.get(id, true).getCoverPath());
    }

    @PostMapping("/{id}/media-session")
    public ResponseEntity<R<Void>> mediaSession(@PathVariable Long id,
            @RequestHeader("Authorization") String authorization, HttpServletRequest request) {
        if (!authorization.startsWith("Bearer ")) throw new MateClawException(401, "请先登录");
        videos.playablePath(id);
        String path = request.getContextPath() + "/api/v1/learning-videos/" + id + "/stream";
        var cookie = ResponseCookie.from(LearningVideoAccess.COOKIE, access.issueCookie(authorization.substring(7), id))
                .httpOnly(true).secure(secureCookie).sameSite("Strict").path(path).maxAge(Duration.ofHours(2)).build();
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, cookie.toString()).body(R.ok());
    }

    @GetMapping("/{id}/stream")
    public ResponseEntity<Resource> stream(@PathVariable Long id,
            @CookieValue(name = LearningVideoAccess.COOKIE, required = false) String cookie) {
        access.authorize(cookie, id);
        var path = videos.playablePath(id);
        String type = path.toString().toLowerCase(Locale.ROOT).endsWith(".webm") ? "video/webm" : "video/mp4";
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(type)).body(new FileSystemResource(path));
    }
}
