package vip.mate.announcement;

import io.jsonwebtoken.Jwts;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.util.ReflectionTestUtils;
import vip.mate.agent.repository.AgentMapper;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.service.AuthService;
import vip.mate.auth.service.AuthSessionStore;
import vip.mate.config.WorkspaceAccessInterceptor;
import vip.mate.workspace.core.service.WorkspaceService;
import vip.mate.exception.GlobalExceptionHandler;
import vip.mate.i18n.I18nService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AnnouncementMediaTest {
    @TempDir Path root;
    private AuthService auth;
    private AuthSessionStore sessions;
    private LearningVideoAccess media;
    private AnnouncementService announcements;
    private LearningVideoService videos;
    private UserEntity user;

    @BeforeEach void setup() throws Exception {
        SecurityContextHolder.clearContext();
        Files.createDirectories(root.resolve("26日"));
        Files.write(root.resolve("26日/上午.mp4"), new byte[]{0, 1, 2, 3, 4, 5, 6, 7});
        auth = mock(AuthService.class);
        sessions = mock(AuthSessionStore.class);
        announcements = mock(AnnouncementService.class);
        user = new UserEntity();
        user.setId(2L); user.setUsername("reader"); user.setRole("user"); user.setEnabled(true); user.setTokenVersion(0L);
        when(auth.findByUsername("reader")).thenReturn(user);
        when(sessions.active("session", 2L)).thenReturn(true);
        when(auth.parseClaims("login-token")).thenReturn(Jwts.claims().subject("reader").add("userId", 2L)
                .add("ver", 0L).add("sid", "session").expiration(new Date(System.currentTimeMillis() + 3600000)).build());
        media = new LearningVideoAccess(root.toString(), "test-secret-only", auth, sessions);
        videos = mock(LearningVideoService.class);
        when(videos.playablePath(7L)).thenReturn(root.resolve("26日/上午.mp4"));
    }

    @Test void pathsCannotEscapeMediaDirectoryAndIncompleteUploadsAreHidden() throws Exception {
        assertEquals(List.of("26日/上午.mp4"), media.files());
        assertThrows(Exception.class, () -> media.resolve("../secret.mp4"));
        assertThrows(Exception.class, () -> media.resolve(root.resolve("26日/上午.mp4").toString()));
        Files.writeString(root.resolve("pending.mp4.part"), "partial");
        assertEquals(1, media.files().size());
        assertThrows(Exception.class, () -> media.resolve("pending.mp4.part"));
        assertEquals(8, Files.size(media.resolve("26日/上午.mp4")));
    }

    @Test void scopedTicketRejectsOtherVideosRevocationAndPasswordChanges() {
        String cookie = media.issueCookie("login-token", 7L);
        assertDoesNotThrow(() -> media.authorize(cookie, 7L));
        assertThrows(Exception.class, () -> media.authorize(cookie, 8L));
        assertThrows(Exception.class, () -> media.authorize("login-token", 7L));
        assertThrows(Exception.class, () -> media.authorize(null, 7L));
        when(sessions.active("session", 2L)).thenReturn(false);
        assertThrows(Exception.class, () -> media.authorize(cookie, 7L));
        when(sessions.active("session", 2L)).thenReturn(true);
        user.setTokenVersion(1L);
        assertThrows(Exception.class, () -> media.authorize(cookie, 7L));
        user.setTokenVersion(0L); user.setEnabled(false);
        assertThrows(Exception.class, () -> media.authorize(cookie, 7L));
    }

    @Test void mvcStreamsOnlyRequestedBytesAndScopesCookieToContextPath() throws Exception {
        var controller = new LearningVideoController(videos, mock(PortalMediaStorage.class), media);
        ReflectionTestUtils.setField(controller, "secureCookie", true);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler(mock(I18nService.class))).build();
        String cookie = media.issueCookie("login-token", 7L);
        mvc.perform(get("/api/v1/learning-videos/7/stream").cookie(new Cookie(LearningVideoAccess.COOKIE, cookie))
                .header("Range", "bytes=2-4"))
                .andExpect(status().isPartialContent()).andExpect(header().string("Content-Range", "bytes 2-4/8"))
                .andExpect(content().bytes(new byte[]{2, 3, 4}));
        mvc.perform(get("/api/v1/learning-videos/7/stream").cookie(new Cookie(LearningVideoAccess.COOKIE, cookie))
                .header("Range", "bytes=99-100")).andExpect(status().isRequestedRangeNotSatisfiable());
        mvc.perform(post("/portal/api/v1/learning-videos/7/media-session").contextPath("/portal")
                .principal(new UsernamePasswordAuthenticationToken("reader", "unused"))
                .header("Authorization", "Bearer login-token"))
                .andExpect(status().isOk()).andExpect(header().string("Set-Cookie", org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("Path=/portal/api/v1/learning-videos/7/stream"),
                        org.hamcrest.Matchers.containsString("HttpOnly"), org.hamcrest.Matchers.containsString("Secure"),
                        org.hamcrest.Matchers.containsString("SameSite=Strict"))));
        mvc.perform(get("/api/v1/learning-videos/7/stream")).andExpect(status().isUnauthorized());
        when(sessions.active("session", 2L)).thenReturn(false);
        mvc.perform(get("/api/v1/learning-videos/7/stream").cookie(new Cookie(LearningVideoAccess.COOKIE, cookie)))
                .andExpect(status().isUnauthorized());
    }

    @Test void ordinaryUsersCannotPublishEditWithdrawOrListServerFiles() throws Exception {
        var interceptor = new WorkspaceAccessInterceptor(mock(WorkspaceService.class), auth, mock(AgentMapper.class));
        var storage = mock(PortalMediaStorage.class);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new AnnouncementController(announcements, storage, auth),
                new LearningVideoController(videos, storage, media))
                .addInterceptors(interceptor).build();
        var identity = new UsernamePasswordAuthenticationToken("reader", "unused", List.of());
        SecurityContextHolder.getContext().setAuthentication(identity);
        try {
            mvc.perform(post("/api/v1/announcements/admin").contentType("application/json").content("{}"))
                    .andExpect(status().isForbidden());
            mvc.perform(put("/api/v1/announcements/admin/7").contentType("application/json").content("{}"))
                    .andExpect(status().isForbidden());
            mvc.perform(post("/api/v1/announcements/admin/7/publish")).andExpect(status().isForbidden());
            mvc.perform(post("/api/v1/announcements/admin/7/withdraw")).andExpect(status().isForbidden());
            mvc.perform(get("/api/v1/learning-videos/admin/existing")).andExpect(status().isForbidden());
            mvc.perform(get("/api/v1/learning-videos/admin/7/cover")).andExpect(status().isForbidden());
            mvc.perform(multipart("/api/v1/learning-videos/admin").param("title", "培训")).andExpect(status().isForbidden());
            mvc.perform(put("/api/v1/learning-videos/admin/7/video").contentType("application/octet-stream")
                    .content(new byte[]{1, 2})).andExpect(status().isForbidden());
            verifyNoInteractions(announcements);
        } finally { SecurityContextHolder.clearContext(); }
    }
}
