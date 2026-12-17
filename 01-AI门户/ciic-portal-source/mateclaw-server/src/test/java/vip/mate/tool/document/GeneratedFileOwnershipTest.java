package vip.mate.tool.document;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import vip.mate.agent.context.ChatOrigin;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.service.AuthService;
import vip.mate.exception.MateClawException;
import vip.mate.workspace.conversation.ConversationService;
import vip.mate.workspace.conversation.model.ConversationEntity;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Base64;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class GeneratedFileOwnershipTest {
    @TempDir Path dir;
    private final AuthService auth = mock(AuthService.class);
    private final ConversationService conversations = mock(ConversationService.class);
    private final UserEntity alice = new UserEntity();
    private final UserEntity bob = new UserEntity();
    private final ConversationEntity conversation = new ConversationEntity();
    @BeforeEach void setup() {
        alice.setUsername("alice"); alice.setEnabled(true); alice.setRole("user");
        bob.setUsername("bob"); bob.setEnabled(true); bob.setRole("admin");
        when(auth.findByUsername("alice")).thenReturn(alice); when(auth.findByUsername("bob")).thenReturn(bob);
        conversation.setUsername("alice"); conversation.setWorkspaceId(11L);
        when(conversations.findByConversationId("conv-a")).thenReturn(conversation);
    }
    private GeneratedFileController controller(GeneratedFileCache cache) {
        return new GeneratedFileController(cache, new GeneratedFileAccessService(auth, conversations));
    }
    private UsernamePasswordAuthenticationToken login(String name) { return new UsernamePasswordAuthenticationToken(name, null, List.of()); }
    private String file(GeneratedFileCache cache) {
        return cache.put("private report".getBytes(), "报告.txt", "text/plain", ChatOrigin.web("conv-a", "alice", 11L, null).toToolContext());
    }
    @Test void ownerCanDownloadAfterCacheRestart() {
        var cache = new GeneratedFileCache(dir); String id = file(cache);
        var response = controller(new GeneratedFileCache(dir)).download(id, 11L, login("alice"));
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
    }
    @Test void foreignUserAndGlobalAdminCannotReadPrivateFileEvenWithKnownId() {
        var cache = new GeneratedFileCache(dir); String id = file(cache);
        assertThatThrownBy(() -> controller(cache).download(id, 11L, login("bob")))
                .isInstanceOfSatisfying(MateClawException.class, e -> assertThat(e.getCode()).isEqualTo(403));
    }
    @Test void wrongWorkspaceCannotReadOwnFile() {
        var cache = new GeneratedFileCache(dir); String id = file(cache);
        assertThatThrownBy(() -> controller(cache).download(id, 22L, login("alice"))).isInstanceOf(MateClawException.class);
    }
    @Test void anonymousCannotEvenLookupFile() {
        var cache = mock(GeneratedFileCache.class);
        assertThatThrownBy(() -> controller(cache).download("known-id", 11L, null))
                .isInstanceOfSatisfying(MateClawException.class, e -> assertThat(e.getCode()).isEqualTo(401));
        verifyNoInteractions(cache);
    }
    @Test void oldMetadataIsRetainedButNotAutomaticallyClaimed() throws Exception {
        Files.write(dir.resolve("legacy"), "old report".getBytes());
        Files.writeString(dir.resolve("legacy.meta"), Long.MAX_VALUE + "\ttext/plain\t" + Base64.getEncoder().encodeToString("old.txt".getBytes(StandardCharsets.UTF_8)));
        var cache = new GeneratedFileCache(dir);
        assertThat(cache.get("legacy")).isPresent();
        assertThatThrownBy(() -> controller(cache).download("legacy", 11L, login("alice"))).isInstanceOf(MateClawException.class);
        assertThat(Files.exists(dir.resolve("legacy"))).isTrue();
    }
    @Test void missingConversationAndDisabledAccountLoseAccess() {
        var cache = new GeneratedFileCache(dir); String id = file(cache);
        when(conversations.findByConversationId("conv-a")).thenReturn(null);
        assertThatThrownBy(() -> controller(cache).download(id, 11L, login("alice"))).isInstanceOf(MateClawException.class);
        alice.setEnabled(false);
        assertThatThrownBy(() -> controller(cache).download(id, 11L, login("alice")))
                .isInstanceOfSatisfying(MateClawException.class, e -> assertThat(e.getCode()).isEqualTo(401));
    }
    @Test void renderingAndSourceRegistrationBothPersistScope() throws Exception {
        var cache = new GeneratedFileCache(dir); var ctx = ChatOrigin.web("conv-a", "alice", 11L, null).toToolContext();
        String output = GeneratedFileLink.resultZh(new byte[]{1}, "report.docx", "application/octet-stream", cache, "文档", ctx);
        var matcher = GeneratedFileCache.GENERATED_URL_PATTERN.matcher(output); assertThat(matcher.find()).isTrue();
        String id = matcher.group(1);
        assertThat(new GeneratedFileCache(dir).get(id).orElseThrow().scope()).isEqualTo(new GeneratedFileCache.AccessScope("conv-a", 11L));
        Path source = dir.resolve("source.txt"); Files.writeString(source, "source");
        String sourceId = cache.putFromSource(new byte[]{2}, "source.txt", "text/plain", source, ctx);
        assertThat(cache.get(sourceId).orElseThrow().scope().conversationId()).isEqualTo("conv-a");
        assertThat(new GeneratedFileCache(dir).findIdByFilename("source.txt", null)).contains(sourceId);
    }
    @Test void activeGeneratedFileDownloadsInsteadOfExecuting() {
        var cache = new GeneratedFileCache(dir);
        String id = cache.put("<svg/>".getBytes(), "preview.svg", "image/svg+xml", ChatOrigin.web("conv-a", "alice", 11L, null).toToolContext());
        assertThat(controller(cache).download(id, 11L, login("alice")).getHeaders().getContentDisposition().isAttachment()).isTrue();
    }

}
