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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import vip.mate.announcement.repository.AnnouncementMapper;
import vip.mate.announcement.repository.AnnouncementShownMapper;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.service.AuthService;
import vip.mate.exception.GlobalExceptionHandler;
import vip.mate.i18n.I18nService;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AnnouncementServiceTest {
    private AnnouncementService service;
    private AnnouncementMapper mapper;
    private PortalMediaStorage storage;
    @TempDir Path mediaRoot;

    @BeforeEach void setup() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/h2/V182__portal_announcements.sql")).execute(ds);
        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.setEnvironment(new Environment("test", new JdbcTransactionFactory(), ds));
        config.addMapper(AnnouncementMapper.class);
        config.addMapper(AnnouncementShownMapper.class);
        var template = new SqlSessionTemplate(new MybatisSqlSessionFactoryBuilder().build(config));
        mapper = template.getMapper(AnnouncementMapper.class);
        storage = new PortalMediaStorage(mediaRoot.toString(), 1024);
        service = new AnnouncementService(mapper, template.getMapper(AnnouncementShownMapper.class), new ObjectMapper(), storage);
    }

    private AnnouncementService.View create(String title) {
        return service.create(new AnnouncementService.Input(title, "培训说明", List.of()), 1L);
    }

    @Test void draftPublishClaimAndWithdrawRespectUserIsolation() {
        var draft = create("培训录像");
        long id = Long.parseLong(draft.id());
        assertTrue(service.list(2L, false, 0).isEmpty());
        assertThrows(Exception.class, () -> service.claim(id, 2L));
        service.publish(id);
        assertEquals(1, service.pending(2L).size());
        assertNotNull(service.claim(id, 2L));
        assertNull(service.claim(id, 2L));
        assertTrue(service.pending(2L).isEmpty());
        assertEquals(1, service.pending(3L).size());
        assertTrue(service.list(2L, false, 0).getFirst().autoShown());
        assertFalse(service.list(3L, false, 0).getFirst().autoShown());
        assertThrows(Exception.class, () -> service.edit(id, new AnnouncementService.Input("修改", "正文", List.of())));
        service.withdraw(id);
        assertTrue(service.list(2L, false, 0).isEmpty());
        assertThrows(Exception.class, () -> service.get(id, false));
        assertThrows(Exception.class, () -> service.publish(id));
    }

    @Test void concurrentTabsClaimOnlyOneAutomaticPopup() throws Exception {
        long id = Long.parseLong(create("并发公告").id());
        service.publish(id);
        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Callable<Boolean>> jobs = IntStream.range(0, 8)
                    .mapToObj(i -> (Callable<Boolean>) () -> service.claim(id, 9L) != null).toList();
            int winners = 0;
            for (var result : pool.invokeAll(jobs)) if (result.get()) winners++;
            assertEquals(1, winners);
        }
    }

    @Test void olderPendingAnnouncementsAreNotLostBehindFirstPage() {
        for (int i = 0; i < 51; i++) service.publish(Long.parseLong(create("公告" + i).id()));
        assertEquals(50, service.list(2L, false, 0).size());
        assertEquals(1, service.list(2L, false, 1).size());
        for (var item : service.pending(2L)) service.claim(Long.parseLong(item.id()), 2L);
        assertEquals(1, service.pending(2L).size());
    }

    @Test void draftCanBeEditedAndInputIsBounded() {
        var item = create("初稿");
        service.edit(Long.parseLong(item.id()), new AnnouncementService.Input("新标题", "新内容", List.of()));
        assertEquals("新标题", service.get(Long.parseLong(item.id()), true).title());
        assertThrows(Exception.class, () -> create(" "));
        assertThrows(Exception.class, () -> create("a".repeat(161)));
        assertEquals("DRAFT", mapper.selectById(Long.valueOf(item.id())).getStatus());
    }

    @Test void oldAnnouncementVideoReferencesAreNotExposedAsImages() {
        long id = Long.parseLong(create("旧公告").id());
        var entity = mapper.selectById(id);
        entity.setMediaJson("[\"26日/上午.mp4\"]");
        mapper.updateById(entity);
        service.publish(id);
        assertEquals(List.of(), service.get(id, false).images());
        assertEquals("[\"26日/上午.mp4\"]", mapper.selectById(id).getMediaJson());
    }

    @Test void multipartAnnouncementImageIsOnlyServedToReadersAfterPublishing() throws Exception {
        var auth = mock(AuthService.class);
        var user = new UserEntity();
        user.setId(1L);
        when(auth.findByUsername("editor")).thenReturn(user);
        var identity = new UsernamePasswordAuthenticationToken("editor", "");
        var mvc = MockMvcBuilders.standaloneSetup(new AnnouncementController(service, storage, auth))
                .setControllerAdvice(new GlobalExceptionHandler(mock(I18nService.class))).build();
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 0};
        var jsonPart = new MockMultipartFile("announcement", "announcement.json", "application/json",
                "{\"title\":\"通知\",\"content\":\"正文\",\"images\":[]}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var imagePart = new MockMultipartFile("images", "notice.png", "image/png", png);
        var response = mvc.perform(multipart("/api/v1/announcements/admin").file(jsonPart).file(imagePart).principal(identity))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.images.length()").value(1))
                .andReturn().getResponse().getContentAsString();
        long id = new ObjectMapper().readTree(response).path("data").path("id").asLong();
        String path = "/api/v1/announcements/" + id + "/images/0";
        mvc.perform(get(path).principal(identity)).andExpect(status().isNotFound());
        service.publish(id);
        mvc.perform(get(path).principal(identity)).andExpect(status().isOk()).andExpect(content().contentType("image/png"))
                .andExpect(content().bytes(png)).andExpect(header().string("X-Content-Type-Options", "nosniff"));
        service.withdraw(id);
        mvc.perform(get(path).principal(identity)).andExpect(status().isNotFound());
    }
}
