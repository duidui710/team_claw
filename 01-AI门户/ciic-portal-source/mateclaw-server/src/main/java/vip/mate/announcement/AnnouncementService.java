package vip.mate.announcement;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import vip.mate.announcement.model.AnnouncementEntity;
import vip.mate.announcement.repository.AnnouncementMapper;
import vip.mate.announcement.repository.AnnouncementShownMapper;
import vip.mate.exception.MateClawException;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class AnnouncementService {
    private final AnnouncementMapper mapper;
    private final AnnouncementShownMapper shown;
    private final ObjectMapper json;
    private final PortalMediaStorage media;

    public record Input(String title, String content, List<String> images) {}
    public record View(String id, String title, String content, List<String> images,
                       String status, Long createdAt, Long publishedAt, boolean autoShown) {}

    public List<View> pending(Long userId) {
        return mapper.pending(userId).stream().map(e -> view(e, false)).toList();
    }

    public List<View> list(Long userId, boolean admin, int page) {
        int offset = Math.min(Math.max(page, 0), 10000) * 50;
        Set<Long> seen = Set.copyOf(shown.shownIds(userId));
        return mapper.selectList(new LambdaQueryWrapper<AnnouncementEntity>()
                .eq(!admin, AnnouncementEntity::getStatus, "PUBLISHED")
                .orderByDesc(AnnouncementEntity::getCreatedAt).orderByDesc(AnnouncementEntity::getId)
                .last("LIMIT 50 OFFSET " + offset)).stream().map(e -> view(e, seen.contains(e.getId()))).toList();
    }

    public View get(Long id, boolean admin) {
        AnnouncementEntity e = mapper.selectById(id);
        if (e == null || (!admin && !"PUBLISHED".equals(e.getStatus())))
            throw new MateClawException(404, "公告不存在或已撤回");
        return view(e, false);
    }

    public View create(Input input, Long author) {
        validate(input);
        AnnouncementEntity e = new AnnouncementEntity();
        e.setTitle(input.title().trim());
        e.setContent(input.content().trim());
        e.setMediaJson(encode(input.images()));
        e.setStatus("DRAFT");
        e.setAuthorId(author);
        e.setCreatedAt(System.currentTimeMillis());
        mapper.insert(e);
        return view(e, false);
    }

    public void edit(Long id, Input input) {
        validate(input);
        int changed = mapper.update(null, new LambdaUpdateWrapper<AnnouncementEntity>()
                .eq(AnnouncementEntity::getId, id).eq(AnnouncementEntity::getStatus, "DRAFT")
                .set(AnnouncementEntity::getTitle, input.title().trim())
                .set(AnnouncementEntity::getContent, input.content().trim())
                .set(AnnouncementEntity::getMediaJson, encode(input.images())));
        if (changed != 1) throw new MateClawException(409, "只能编辑草稿；已发布公告请撤回后新建");
    }

    public void publish(Long id) {
        View draft = get(id, true);
        for (String path : draft.images()) media.resolve(path);
        if (mapper.update(null, new LambdaUpdateWrapper<AnnouncementEntity>()
                .eq(AnnouncementEntity::getId, id).eq(AnnouncementEntity::getStatus, "DRAFT")
                .set(AnnouncementEntity::getStatus, "PUBLISHED")
                .set(AnnouncementEntity::getPublishedAt, System.currentTimeMillis())) != 1)
            throw new MateClawException(409, "公告已发布或已撤回，请刷新");
    }

    public void withdraw(Long id) {
        if (mapper.update(null, new LambdaUpdateWrapper<AnnouncementEntity>()
                .eq(AnnouncementEntity::getId, id).eq(AnnouncementEntity::getStatus, "PUBLISHED")
                .set(AnnouncementEntity::getStatus, "WITHDRAWN")) != 1)
            throw new MateClawException(409, "只能撤回已发布公告");
    }

    public View claim(Long id, Long userId) {
        View item = get(id, false);
        try { shown.claim(id, userId, System.currentTimeMillis()); }
        catch (DuplicateKeyException alreadyShown) { return null; }
        return item;
    }

    private void validate(Input input) {
        if (input == null || input.title() == null || input.title().isBlank() || input.title().length() > 160
                || input.content() == null || input.content().isBlank() || input.content().length() > 30000)
            throw new MateClawException(400, "标题必填且不超过160字，正文必填且不超过30000字");
        if (input.images() != null) {
            if (input.images().size() > 8) throw new MateClawException(400, "单条公告最多上传 8 张图片");
            for (String path : input.images()) {
                if (!PortalMediaStorage.isImageKey(path)) throw new MateClawException(400, "公告仅支持图片");
                media.resolve(path);
            }
        }
    }

    public <T> T withUploads(Input input, List<MultipartFile> files, java.util.function.Function<Input, T> save) {
        validate(input);
        List<String> images = new ArrayList<>(input.images() == null ? List.of() : input.images());
        if (files == null || files.isEmpty()) return save.apply(input);
        if (images.size() + files.size() > 8) throw new MateClawException(400, "单条公告最多上传 8 张图片");
        List<String> uploaded = new ArrayList<>();
        try {
            for (MultipartFile file : files) uploaded.add(media.image(file));
            images.addAll(uploaded);
            return save.apply(new Input(input.title(), input.content(), images));
        } catch (RuntimeException failure) {
            uploaded.forEach(media::discardNewUpload);
            throw failure;
        }
    }

    private String encode(List<String> images) {
        try { return json.writeValueAsString(images == null ? List.of() : images.stream().distinct().toList()); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    private View view(AnnouncementEntity e, boolean seen) {
        try {
            List<String> stored = json.readValue(e.getMediaJson(), new TypeReference<>() {});
            // Older rows contain video paths. Leave them on disk, but never expose them from announcements.
            List<String> images = stored == null ? List.of() : stored.stream().filter(PortalMediaStorage::isImageKey).toList();
            return new View(e.getId().toString(), e.getTitle(), e.getContent(), images, e.getStatus(),
                    e.getCreatedAt(), e.getPublishedAt(), seen);
        } catch (Exception ex) { throw new IllegalStateException("Invalid announcement media metadata", ex); }
    }
}
