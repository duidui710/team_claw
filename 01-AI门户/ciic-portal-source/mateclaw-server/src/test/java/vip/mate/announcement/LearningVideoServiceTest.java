package vip.mate.announcement;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import vip.mate.announcement.repository.LearningVideoMapper;
import vip.mate.exception.MateClawException;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class LearningVideoServiceTest {
    private static final byte[] VIDEO = {0, 0, 0, 16, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 0, 0, 0, 0};
    private static final byte[] IMAGE = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 0};
    @TempDir Path root;
    private PortalMediaStorage storage;
    private LearningVideoAccess access;
    private LearningVideoService service;

    @BeforeEach void setup() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/h2/V183__portal_learning_videos.sql")).execute(ds);
        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.setEnvironment(new Environment("test", new JdbcTransactionFactory(), ds));
        config.addMapper(LearningVideoMapper.class);
        var template = new SqlSessionTemplate(new MybatisSqlSessionFactoryBuilder().build(config));
        storage = new PortalMediaStorage(root.toString(), 40);
        access = mock(LearningVideoAccess.class);
        service = new LearningVideoService(template.getMapper(LearningVideoMapper.class), storage, access);
    }

    @Test void fileBecomesVisibleOnlyAfterSuccessfulUploadAndMetadataCanBeEdited() throws Exception {
        var cover = new MockMultipartFile("cover", "cover.png", "image/png", IMAGE);
        var draft = service.save(null, "开始使用", "课程简介", cover, null);
        long id = Long.parseLong(draft.id());
        assertTrue(draft.hasCover());
        assertFalse(draft.playable());
        assertTrue(service.list(false, 0).isEmpty());
        assertEquals(1, service.list(true, 0).size());
        assertThrows(MateClawException.class, () -> service.get(id, false));
        assertThrows(MateClawException.class, () -> service.upload(id, new ByteArrayInputStream(new byte[16]), 16));
        assertTrue(service.list(false, 0).isEmpty());
        var published = service.upload(id, new ByteArrayInputStream(VIDEO), VIDEO.length);
        assertTrue(published.playable());
        assertArrayEquals(VIDEO, Files.readAllBytes(service.playablePath(id)));
        assertArrayEquals(IMAGE, Files.readAllBytes(storage.resolve(service.get(id, false).getCoverPath())));
        service.save(id, "新标题", "", null, null);
        var updated = service.list(false, 0).getFirst();
        assertEquals("新标题", updated.title());
        assertEquals("", updated.description());
        assertTrue(updated.hasCover());
        assertTrue(updated.playable());
    }

    @Test void existingRecordingsCanBeReusedWithoutCopying() throws Exception {
        var existing = root.resolve("legacy.mp4");
        Files.write(existing, VIDEO);
        when(access.resolve("legacy.mp4")).thenReturn(existing);
        var saved = service.save(null, "原录屏", null, null, "legacy.mp4");
        assertTrue(saved.playable());
        assertEquals(existing, service.playablePath(Long.valueOf(saved.id())));
        assertFalse(Files.exists(root.resolve("videos")));
    }

    @Test void oversizedUnknownLengthUploadLeavesNoPartialFileAndFakeImageIsRejected() throws Exception {
        var oversized = Arrays.copyOf(VIDEO, 41);
        assertThrows(MateClawException.class, () -> storage.video(new ByteArrayInputStream(oversized), -1));
        try (var entries = Files.list(root.resolve("videos"))) {
            assertEquals(0, entries.count());
        }
        var fake = new MockMultipartFile("cover", "cover.png", "image/png", "<html>not an image</html>".getBytes());
        assertThrows(MateClawException.class, () -> storage.image(fake));
        assertThrows(MateClawException.class, () -> storage.resolve("../secret"));
    }

    @Test void multipartMetadataAndRawVideoUploadWorkThroughMvc() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new LearningVideoController(service, storage, access)).build();
        var result = mvc.perform(multipart("/api/v1/learning-videos/admin")
                .file(new MockMultipartFile("cover", "cover.png", "image/png", IMAGE))
                .param("title", "入门").param("description", "学习介绍"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.playable").value(false))
                .andReturn().getResponse().getContentAsString();
        String id = new ObjectMapper().readTree(result).path("data").path("id").asText();
        mvc.perform(put("/api/v1/learning-videos/admin/{id}/video", id)
                .contentType("application/octet-stream").content(VIDEO))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.playable").value(true));
        mvc.perform(multipart(HttpMethod.PUT, "/api/v1/learning-videos/admin/{id}", id)
                .param("title", "Updated").param("description", "New description"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.title").value("Updated"));
        mvc.perform(get("/api/v1/learning-videos/{id}/cover", id))
                .andExpect(status().isOk()).andExpect(content().bytes(IMAGE));
    }
}
