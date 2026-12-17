package vip.mate.wiki.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Scheduler;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.MultipartConfigElement;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import vip.mate.exception.MateClawException;
import vip.mate.wiki.WikiProperties;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

/** Sequential, instance-local PDF staging. Only a complete file enters the normal ingest path. */
@Service
@Slf4j
public class WikiPdfUploadService {
    static final int PART_SIZE = 2 * 1024 * 1024;
    private final WikiRawMaterialService materials;
    private final WikiProperties properties;
    private final long limit;
    private final Cache<String, Pending> sessions = Caffeine.newBuilder()
            .expireAfterAccess(Duration.ofMinutes(10))
            .scheduler(Scheduler.systemScheduler())
            .executor(Runnable::run)
            .removalListener((String id, Pending pending, com.github.benmanes.caffeine.cache.RemovalCause cause) -> {
                if (pending != null) pending.close();
            }).build();

    public WikiPdfUploadService(WikiRawMaterialService materials, WikiProperties properties,
                                MultipartConfigElement multipart) {
        this.materials = materials;
        this.properties = properties;
        long max = 100L * 1024 * 1024;
        if (multipart.getMaxFileSize() >= 0) max = Math.min(max, multipart.getMaxFileSize());
        if (multipart.getMaxRequestSize() >= 0) max = Math.min(max, multipart.getMaxRequestSize());
        limit = max;
    }

    public record Upload(long kbId, String user, String title, long size, String mode, boolean confirmed) {}

    private static final class Pending {
        final Upload upload;
        final FileChannel channel;
        final MessageDigest hash;
        Pending(Upload upload) throws IOException {
            this.upload = upload;
            try {
                hash = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            }
            Path temp = Files.createTempFile("wiki-pdf-", ".part");
            channel = FileChannel.open(temp, StandardOpenOption.READ, StandardOpenOption.WRITE,
                    StandardOpenOption.DELETE_ON_CLOSE);
        }
        synchronized void close() {
            try { channel.close(); }
            catch (IOException ex) { log.warn("Could not close staged PDF", ex); }
        }
    }

    private synchronized String start(Upload upload) throws IOException {
        sessions.cleanUp();
        if (sessions.estimatedSize() >= 32 || sessions.asMap().values().stream()
                .filter(p -> p.upload.user().equals(upload.user())).count() >= 6) {
            throw new MateClawException(429, "正在上传的 PDF 较多，请稍后再试");
        }
        String id = UUID.randomUUID().toString();
        sessions.put(id, new Pending(upload));
        return id;
    }

    public Object append(Upload upload, String sessionId, long offset, MultipartFile part) throws IOException {
        if (upload.size() > limit) throw new MateClawException(413, "PDF 超出服务端上传限制");
        if (upload.size() <= PART_SIZE || offset < 0 || offset >= upload.size() || offset % PART_SIZE != 0
                || part.getSize() != Math.min(PART_SIZE, upload.size() - offset)
                || upload.title().length() > 255 || !upload.title().toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")
                || (sessionId == null) != (offset == 0)) {
            throw new MateClawException(400, "PDF 分段信息无效");
        }
        byte[] bytes = part.getBytes();
        if (bytes.length != part.getSize() || (offset == 0 && !new String(bytes, 0, 5,
                java.nio.charset.StandardCharsets.US_ASCII).equals("%PDF-"))) {
            throw new MateClawException(400, "PDF 文件格式或长度不正确");
        }
        String id = sessionId == null ? start(upload) : sessionId;
        Pending pending = sessions.getIfPresent(id);
        if (pending == null || !pending.upload.equals(upload)) {
            throw new MateClawException(409, "上传会话已失效，请重新上传");
        }
        synchronized (pending) {
            if (!pending.channel.isOpen() || pending.channel.position() != offset) {
                throw new MateClawException(409, "上传进度不一致，请重新上传");
            }
            boolean keep = false;
            try {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) pending.channel.write(buffer);
                pending.hash.update(bytes);
                if (pending.channel.position() < upload.size()) {
                    keep = true;
                    return Map.of("uploadId", id, "nextOffset", pending.channel.position());
                }
                Path dir = Path.of(properties.getUploadDir()).toAbsolutePath().normalize();
                Files.createDirectories(dir);
                Path target = Files.createTempFile(dir, "wiki-", ".pdf");
                try {
                    pending.channel.position(0);
                    try (var out = Files.newOutputStream(target)) {
                        if (Channels.newInputStream(pending.channel).transferTo(out) != upload.size()) {
                            throw new IOException("Incomplete PDF");
                        }
                    }
                    return materials.addFile(upload.kbId(), upload.title(), "pdf", "application/pdf",
                            target.toString(), upload.size(), HexFormat.of().formatHex(pending.hash.digest()),
                            upload.mode(), upload.confirmed());
                } catch (IOException | RuntimeException ex) {
                    Files.deleteIfExists(target);
                    throw ex;
                }
            } finally {
                if (!keep) sessions.invalidate(id);
            }
        }
    }

    @PreDestroy
    void close() { sessions.invalidateAll(); }
}
