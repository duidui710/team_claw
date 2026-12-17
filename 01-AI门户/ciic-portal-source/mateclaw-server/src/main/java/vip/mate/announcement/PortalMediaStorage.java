package vip.mate.announcement;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import vip.mate.exception.MateClawException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

@Service
public class PortalMediaStorage {
    public static final long IMAGE_LIMIT = 8L * 1024 * 1024;
    private final Path root;
    private final long videoLimit;

    public PortalMediaStorage(
            @Value("${mateclaw.portal-media.root:./data/portal-media}") String root,
            @Value("${mateclaw.learning-videos.max-bytes:2147483648}") long videoLimit) {
        this.root = Path.of(root).toAbsolutePath().normalize();
        this.videoLimit = videoLimit;
    }

    public String image(MultipartFile file) {
        if (file == null || file.isEmpty() || file.getSize() > IMAGE_LIMIT)
            throw new MateClawException(400, "请选择不超过 8 MB 的图片");
        try (var in = file.getInputStream()) {
            return store(in, IMAGE_LIMIT, true);
        } catch (IOException e) {
            throw new MateClawException(503, "图片上传失败");
        }
    }

    public String video(InputStream stream, long length) throws IOException {
        if (length > videoLimit) throw new MateClawException(413, "视频超过上传大小限制");
        return store(stream, videoLimit, false);
    }

    private String store(InputStream in, long limit, boolean image) throws IOException {
        byte[] head = in.readNBytes(12);
        if (head.length > limit) throw new MateClawException(413, "文件超过上传大小限制");
        String ext = image ? imageExtension(head) : videoExtension(head);
        if (ext == null) throw new MateClawException(400,
                image ? "仅支持 JPG、PNG、WebP、GIF 图片" : "仅支持 MP4 或 WebM 视频");
        String folder = image ? "images" : "videos";
        Files.createDirectories(root.resolve(folder));
        Path directory = root.resolve(folder).toRealPath();
        if (!directory.startsWith(root.toRealPath())) throw new IOException("Invalid media storage directory");
        String filename = UUID.randomUUID() + "." + ext;
        Path temp = Files.createTempFile(directory, ".upload-", ".part");
        try {
            try (var out = Files.newOutputStream(temp)) {
                out.write(head);
                long total = head.length;
                byte[] buffer = new byte[64 * 1024];
                for (int n; (n = in.read(buffer)) != -1;) {
                    total += n;
                    if (total > limit) throw new MateClawException(413, "文件超过上传大小限制");
                    out.write(buffer, 0, n);
                }
            }
            Files.move(temp, directory.resolve(filename));
            return folder + "/" + filename;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static String imageExtension(byte[] h) {
        if (h.length < 12) return null;
        if (prefix(h, 0, 0xff, 0xd8, 0xff)) return "jpg";
        if (prefix(h, 0, 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)) return "png";
        if ("GIF87a".equals(ascii(h, 0, 6)) || "GIF89a".equals(ascii(h, 0, 6))) return "gif";
        if ("RIFF".equals(ascii(h, 0, 4)) && "WEBP".equals(ascii(h, 8, 4))) return "webp";
        return null;
    }

    private static String videoExtension(byte[] h) {
        if (h.length < 12) return null;
        if ("ftyp".equals(ascii(h, 4, 4))) return "mp4";
        return prefix(h, 0, 0x1a, 0x45, 0xdf, 0xa3) ? "webm" : null;
    }

    private static String ascii(byte[] bytes, int start, int length) {
        return new String(bytes, start, length, StandardCharsets.US_ASCII);
    }

    private static boolean prefix(byte[] bytes, int start, int... signature) {
        for (int i = 0; i < signature.length; i++)
            if ((bytes[start + i] & 0xff) != signature[i]) return false;
        return true;
    }

    public static boolean isImageKey(String path) {
        return path != null && path.matches("images/[0-9a-f-]{36}\\.(jpg|png|gif|webp)");
    }

    public Path resolve(String key) {
        if (!isImageKey(key) && (key == null || !key.matches("videos/[0-9a-f-]{36}\\.(mp4|webm)")))
            throw new MateClawException(404, "媒体文件不存在");
        try {
            Path target = root.resolve(key).toRealPath();
            if (target.startsWith(root.toRealPath()) && Files.isRegularFile(target) && Files.isReadable(target))
                return target;
        } catch (IOException ignored) { /* same response as missing file */ }
        throw new MateClawException(404, "媒体文件不存在或无法读取");
    }

    public void discardNewUpload(String key) {
        try { Files.deleteIfExists(resolve(key)); }
        catch (IOException | MateClawException ignored) { /* do not mask the original failure */ }
    }

    public ResponseEntity<Resource> imageResponse(String key) {
        if (!isImageKey(key)) throw new MateClawException(404, "图片不存在");
        String ext = key.substring(key.lastIndexOf('.') + 1);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType("image/" + ("jpg".equals(ext) ? "jpeg" : ext)))
                .body(new FileSystemResource(resolve(key)));
    }
}
