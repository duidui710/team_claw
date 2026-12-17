package vip.mate.announcement;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import vip.mate.announcement.model.LearningVideoEntity;
import vip.mate.announcement.repository.LearningVideoMapper;
import vip.mate.exception.MateClawException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;

@Service
@RequiredArgsConstructor
public class LearningVideoService {
    private static final String EXISTING = "existing:";
    private final LearningVideoMapper mapper;
    private final PortalMediaStorage storage;
    private final LearningVideoAccess access;

    public record View(String id, String title, String description, boolean hasCover,
                       boolean playable, Long createdAt) {}

    public List<View> list(boolean admin, int page) {
        int offset = Math.min(Math.max(page, 0), 10000) * 24;
        return mapper.selectList(new LambdaQueryWrapper<LearningVideoEntity>()
                .isNotNull(!admin, LearningVideoEntity::getVideoPath)
                .orderByDesc(LearningVideoEntity::getCreatedAt)
                .orderByDesc(LearningVideoEntity::getId).last("LIMIT 24 OFFSET " + offset))
                .stream().map(this::view).toList();
    }

    public LearningVideoEntity get(Long id, boolean admin) {
        var video = mapper.selectById(id);
        if (video == null || (!admin && video.getVideoPath() == null))
            throw new MateClawException(404, "视频不存在或尚未上传");
        return video;
    }

    public View save(Long id, String title, String description, MultipartFile cover, String existing) {
        if (title == null || title.isBlank() || title.length() > 160 || (description != null && description.length() > 4000))
            throw new MateClawException(400, "请填写视频标题（最多 160 字），简介最多 4000 字");
        var video = id == null ? new LearningVideoEntity() : get(id, true);
        String selected = null;
        if (existing != null && !existing.isBlank()) {
            access.resolve(existing);
            selected = EXISTING + existing;
        }
        String newCover = cover == null ? null : storage.image(cover);
        try {
            video.setTitle(title.strip());
            video.setDescription(description == null ? "" : description.strip());
            if (newCover != null) video.setCoverPath(newCover);
            if (selected != null) video.setVideoPath(selected);
            if (id == null) {
                video.setCreatedAt(System.currentTimeMillis());
                mapper.insert(video);
            } else {
                var update = new LambdaUpdateWrapper<LearningVideoEntity>()
                        .eq(LearningVideoEntity::getId, id)
                        .set(LearningVideoEntity::getTitle, video.getTitle())
                        .set(LearningVideoEntity::getDescription, video.getDescription())
                        .set(newCover != null, LearningVideoEntity::getCoverPath, newCover)
                        .set(selected != null, LearningVideoEntity::getVideoPath, selected);
                if (mapper.update(null, update) != 1) throw new MateClawException(404, "视频不存在");
            }
            return view(video);
        } catch (RuntimeException e) {
            if (newCover != null) storage.discardNewUpload(newCover);
            throw e;
        }
    }

    public View upload(Long id, InputStream stream, long length) throws IOException {
        get(id, true);
        String key = storage.video(stream, length);
        try {
            if (mapper.update(null, new LambdaUpdateWrapper<LearningVideoEntity>()
                    .eq(LearningVideoEntity::getId, id).set(LearningVideoEntity::getVideoPath, key)) != 1)
                throw new MateClawException(404, "视频不存在");
        } catch (RuntimeException e) {
            storage.discardNewUpload(key);
            throw e;
        }
        return view(get(id, true));
    }

    public Path playablePath(Long id) {
        String path = get(id, false).getVideoPath();
        return path.startsWith(EXISTING) ? access.resolve(path.substring(EXISTING.length())) : storage.resolve(path);
    }

    private View view(LearningVideoEntity e) {
        return new View(e.getId().toString(), e.getTitle(), e.getDescription(), e.getCoverPath() != null,
                e.getVideoPath() != null, e.getCreatedAt());
    }
}
