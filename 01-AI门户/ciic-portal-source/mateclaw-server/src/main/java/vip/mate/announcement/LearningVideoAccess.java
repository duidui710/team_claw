package vip.mate.announcement;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import vip.mate.auth.service.AuthService;
import vip.mate.auth.service.AuthSessionStore;
import vip.mate.exception.MateClawException;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Date;
import java.util.List;
import java.util.Locale;

@Service
public class LearningVideoAccess {
    public static final String COOKIE = "mateclaw_learning_video";
    private final Path root;
    private final SecretKey key;
    private final AuthService auth;
    private final AuthSessionStore sessions;

    public LearningVideoAccess(
            @Value("${mateclaw.learning-videos.existing-root:${mateclaw.announcements.media-root:./data/announcement-media}}") String root,
            @Value("${mateclaw.jwt.secret:MateClaw-Secret-Key-2024-Very-Long-String}") String secret,
            AuthService auth, AuthSessionStore sessions) {
        this.root = Path.of(root).toAbsolutePath().normalize();
        this.auth = auth;
        this.sessions = sessions;
        try {
            // Separate signing key: this cookie can never be used as a portal API JWT.
            this.key = Keys.hmacShaKeyFor(MessageDigest.getInstance("SHA-256")
                    .digest(("mateclaw-learning-video-v1:" + secret).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    public Path resolve(String relative) {
        if (relative == null || relative.isBlank() || relative.length() > 1000 || relative.indexOf('\0') >= 0 || relative.contains("\\")
                || !supported(relative))
            throw new MateClawException(400, "请选择视频目录中的 MP4、M4V 或 WebM 文件");
        try {
            Path path = Path.of(relative);
            if (path.getRoot() != null) throw new MateClawException(400, "请使用视频目录内的相对路径");
            Path base = root.toRealPath();
            Path candidate = root.resolve(path).normalize().toRealPath();
            if (!candidate.startsWith(base) || !Files.isRegularFile(candidate) || !Files.isReadable(candidate))
                throw new MateClawException(404, "视频不存在或无法读取");
            return candidate;
        } catch (InvalidPathException e) { throw new MateClawException(400, "视频文件路径无效"); }
        catch (java.io.IOException e) { throw new MateClawException(404, "视频尚未上传或目录尚未挂载"); }
    }

    public List<String> files() {
        if (!Files.isDirectory(root)) return List.of();
        try (var paths = Files.walk(root, 8)) {
            return paths.filter(Files::isRegularFile).filter(p -> supported(p.toString()))
                    .map(p -> root.relativize(p).toString().replace('\\', '/'))
                    .filter(p -> { try { resolve(p); return true; } catch (Exception e) { return false; } })
                    .sorted().limit(500).toList();
        } catch (java.io.IOException e) { throw new MateClawException(503, "视频目录暂时无法读取"); }
    }

    private boolean supported(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".mp4") || lower.endsWith(".webm") || lower.endsWith(".m4v");
    }

    public String issueCookie(String bearer, Long videoId) {
        var claims = auth.parseClaims(bearer);
        if (claims == null) throw new MateClawException(401, "请重新登录后播放");
        long expires = Math.min(claims.getExpiration().getTime(), System.currentTimeMillis() + 7200000);
        return Jwts.builder().subject(claims.getSubject()).claim("video", videoId.toString())
                .claim("uid", claims.get("userId", Number.class).longValue())
                .claim("ver", claims.get("ver", Number.class).longValue())
                .claim("sid", claims.get("sid", String.class)).expiration(new Date(expires))
                .signWith(key).compact();
    }

    public void authorize(String cookie, Long videoId) {
        try {
            var claims = Jwts.parser().verifyWith(key).build().parseSignedClaims(cookie).getPayload();
            var user = auth.findByUsername(claims.getSubject());
            if (user == null || !Boolean.TRUE.equals(user.getEnabled()) || Integer.valueOf(1).equals(user.getDeleted())
                    || Boolean.TRUE.equals(user.getMustChangePassword())
                    || !videoId.toString().equals(claims.get("video", String.class))
                    || !user.getId().equals(claims.get("uid", Number.class).longValue())
                    || (user.getTokenVersion() == null ? 0L : user.getTokenVersion()) != claims.get("ver", Number.class).longValue()
                    || !sessions.active(claims.get("sid", String.class), user.getId()))
                throw new IllegalArgumentException();
        } catch (Exception e) { throw new MateClawException(401, "播放授权已失效，请重新打开视频"); }
    }
}
