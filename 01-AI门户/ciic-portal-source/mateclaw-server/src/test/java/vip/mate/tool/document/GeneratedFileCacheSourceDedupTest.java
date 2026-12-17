package vip.mate.tool.document;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import vip.mate.agent.context.ChatOrigin;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class GeneratedFileCacheSourceDedupTest {

    @Test
    @DisplayName("automatic surfacing and send_file reuse one id in the same conversation")
    void sameConversationSourceIsIdempotent(@TempDir Path dir) throws Exception {
        GeneratedFileCache cache = new GeneratedFileCache(dir.resolve("cache"));
        Path source = Files.writeString(dir.resolve("report.pdf"), "pdf-body");
        byte[] bytes = Files.readAllBytes(source);
        var ctx = ChatOrigin.web("conv-1", "alice", 10L, dir.toString()).toToolContext();

        String first = cache.putFromSource(bytes, "report.pdf", "application/pdf", source, ctx);
        String second = cache.putFromSource(bytes, "report.pdf", "application/pdf", source, ctx);

        assertEquals(first, second);
        assertEquals(bytes.length, cache.get(first).orElseThrow().bytes().length);
    }

    @Test
    @DisplayName("identical files in different conversations never share a download id")
    void differentConversationsStayIsolated(@TempDir Path dir) throws Exception {
        GeneratedFileCache cache = new GeneratedFileCache(dir.resolve("cache"));
        Path source = Files.writeString(dir.resolve("report.pdf"), "same-body");
        byte[] bytes = Files.readAllBytes(source);
        var firstCtx = ChatOrigin.web("conv-1", "alice", 10L, dir.toString()).toToolContext();
        var secondCtx = ChatOrigin.web("conv-2", "bob", 20L, dir.toString()).toToolContext();

        String first = cache.putFromSource(bytes, "report.pdf", "application/pdf", source, firstCtx);
        String second = cache.putFromSource(bytes, "report.pdf", "application/pdf", source, secondCtx);

        assertNotEquals(first, second);
    }

    @Test
    @DisplayName("changed content at the same path gets a new download id")
    void changedSourceGetsNewId(@TempDir Path dir) throws Exception {
        GeneratedFileCache cache = new GeneratedFileCache(dir.resolve("cache"));
        Path source = Files.writeString(dir.resolve("report.pdf"), "version-one");
        var ctx = ChatOrigin.web("conv-1", "alice", 10L, dir.toString()).toToolContext();

        byte[] firstBytes = Files.readAllBytes(source);
        String first = cache.putFromSource(
                firstBytes, "report.pdf", "application/pdf", source, ctx);

        byte[] secondBytes = "version-two".getBytes(StandardCharsets.UTF_8);
        Files.write(source, secondBytes);
        String second = cache.putFromSource(
                secondBytes, "report.pdf", "application/pdf", source, ctx);

        assertNotEquals(first, second);
    }

    @Test
    @DisplayName("missing conversation context does not deduplicate across unknown callers")
    void unscopedCallsDoNotShareIds(@TempDir Path dir) throws Exception {
        GeneratedFileCache cache = new GeneratedFileCache(dir.resolve("cache"));
        Path source = Files.writeString(dir.resolve("report.pdf"), "same-body");
        byte[] bytes = Files.readAllBytes(source);

        String first = cache.putFromSource(bytes, "report.pdf", "application/pdf", source, null);
        String second = cache.putFromSource(bytes, "report.pdf", "application/pdf", source, null);

        assertNotEquals(first, second);
    }
}
