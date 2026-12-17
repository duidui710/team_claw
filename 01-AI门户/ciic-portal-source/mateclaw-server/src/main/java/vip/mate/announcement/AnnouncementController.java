package vip.mate.announcement;

import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import vip.mate.auth.service.AuthService;
import vip.mate.common.result.R;
import vip.mate.exception.MateClawException;
import vip.mate.workspace.core.annotation.RequireGlobalAdmin;

import java.util.List;

@RestController
@RequestMapping("/api/v1/announcements")
@RequiredArgsConstructor
public class AnnouncementController {
    private final AnnouncementService announcements;
    private final PortalMediaStorage media;
    private final AuthService auth;

    private Long user(Authentication identity) {
        var user = identity == null ? null : auth.findByUsername(identity.getName());
        if (user == null) throw new MateClawException(401, "请先登录");
        return user.getId();
    }

    @GetMapping
    public R<List<AnnouncementService.View>> list(Authentication identity, @RequestParam(defaultValue = "0") int page) {
        return R.ok(announcements.list(user(identity), false, page));
    }

    @GetMapping("/{id}")
    public R<AnnouncementService.View> detail(@PathVariable Long id, Authentication identity) {
        user(identity);
        return R.ok(announcements.get(id, false));
    }

    @GetMapping("/pending")
    public R<List<AnnouncementService.View>> pending(Authentication identity) {
        return R.ok(announcements.pending(user(identity)));
    }

    @PostMapping("/{id}/claim")
    public R<AnnouncementService.View> claim(@PathVariable Long id, Authentication identity) {
        return R.ok(announcements.claim(id, user(identity)));
    }

    @GetMapping("/admin")
    @RequireGlobalAdmin
    public R<List<AnnouncementService.View>> adminList(Authentication identity, @RequestParam(defaultValue = "0") int page) {
        return R.ok(announcements.list(user(identity), true, page));
    }

    @PostMapping(path = "/admin", consumes = MediaType.APPLICATION_JSON_VALUE)
    @RequireGlobalAdmin
    public R<AnnouncementService.View> create(@RequestBody AnnouncementService.Input input, Authentication identity) {
        return R.ok(announcements.create(input, user(identity)));
    }

    @PutMapping(path = "/admin/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @RequireGlobalAdmin
    public R<Void> edit(@PathVariable Long id, @RequestBody AnnouncementService.Input input) {
        announcements.edit(id, input);
        return R.ok();
    }

    @PostMapping(path = "/admin", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequireGlobalAdmin
    public R<AnnouncementService.View> createWithImages(
            @RequestPart("announcement") AnnouncementService.Input input,
            @RequestPart(value = "images", required = false) List<MultipartFile> files, Authentication identity) {
        Long author = user(identity);
        return R.ok(announcements.withUploads(input, files, value -> announcements.create(value, author)));
    }

    @PutMapping(path = "/admin/{id}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequireGlobalAdmin
    public R<Void> editWithImages(@PathVariable Long id,
            @RequestPart("announcement") AnnouncementService.Input input,
            @RequestPart(value = "images", required = false) List<MultipartFile> files) {
        return announcements.withUploads(input, files, value -> {
            announcements.edit(id, value);
            return R.ok();
        });
    }

    @PostMapping("/admin/{id}/publish")
    @RequireGlobalAdmin
    public R<Void> publish(@PathVariable Long id) { announcements.publish(id); return R.ok(); }

    @PostMapping("/admin/{id}/withdraw")
    @RequireGlobalAdmin
    public R<Void> withdraw(@PathVariable Long id) { announcements.withdraw(id); return R.ok(); }

    @GetMapping("/{id}/images/{index}")
    public ResponseEntity<Resource> image(@PathVariable Long id, @PathVariable int index, Authentication identity) {
        user(identity);
        return imageAt(announcements.get(id, false), index);
    }

    @GetMapping("/admin/{id}/images/{index}")
    @RequireGlobalAdmin
    public ResponseEntity<Resource> draftImage(@PathVariable Long id, @PathVariable int index) {
        return imageAt(announcements.get(id, true), index);
    }

    private ResponseEntity<Resource> imageAt(AnnouncementService.View item, int index) {
        if (index < 0 || index >= item.images().size()) throw new MateClawException(404, "图片不存在");
        return media.imageResponse(item.images().get(index));
    }
}
