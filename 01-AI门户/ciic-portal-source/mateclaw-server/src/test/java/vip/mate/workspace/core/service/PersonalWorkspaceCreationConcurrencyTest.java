package vip.mate.workspace.core.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import vip.mate.auth.model.UserEntity;
import vip.mate.workspace.core.model.WorkspaceEntity;

import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PersonalWorkspaceCreationConcurrencyTest {
    @Test void simultaneousFirstRequestsCommitOnlyOneWorkspace() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:personal-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(source);
        jdbc.execute("CREATE TABLE mate_user (id BIGINT PRIMARY KEY, deleted INT)");
        jdbc.execute("CREATE TABLE mate_workspace (id BIGINT PRIMARY KEY, owner_id BIGINT, slug VARCHAR(128) UNIQUE, description VARCHAR(255), create_time TIMESTAMP, deleted INT)");
        jdbc.execute("CREATE TABLE mate_workspace_member (workspace_id BIGINT, user_id BIGINT, deleted INT)");
        jdbc.update("INSERT INTO mate_user VALUES (11, 0)");
        var workspaces = mock(WorkspaceService.class);
        var creates = new AtomicInteger();
        when(workspaces.getBySlug(anyString())).thenAnswer(call -> {
            var rows = jdbc.queryForList("SELECT id, owner_id FROM mate_workspace WHERE slug = ?", call.getArgument(0, String.class));
            if (rows.isEmpty()) return null;
            var entity = new WorkspaceEntity();
            entity.setId(((Number) rows.getFirst().get("ID")).longValue());
            entity.setOwnerId(((Number) rows.getFirst().get("OWNER_ID")).longValue());
            return entity;
        });
        when(workspaces.create(any(), eq(11L))).thenAnswer(call -> {
            WorkspaceEntity entity = call.getArgument(0);
            long id = 1000L + creates.incrementAndGet();
            jdbc.update("INSERT INTO mate_workspace VALUES (?, 11, ?, ?, CURRENT_TIMESTAMP, 0)", id, entity.getSlug(), entity.getDescription());
            entity.setId(id); entity.setOwnerId(11L); return entity;
        });
        var service = new PersonalWorkspaceService(workspaces, jdbc);
        ReflectionTestUtils.setField(service, "workspaceRoot", "data/personal-concurrency-test");
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
        transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        var user = new UserEntity(); user.setId(11L);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> transaction.execute(status -> service.getOrCreate(user).getId()));
            var second = executor.submit(() -> transaction.execute(status -> service.getOrCreate(user).getId()));
            assertEquals(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        }
        assertEquals(1, creates.get());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM mate_workspace", Integer.class));
        jdbc.execute("SHUTDOWN");
    }
}
