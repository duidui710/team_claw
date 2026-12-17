package vip.mate.wiki.service;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class WikiIngestPublicationTest {
    @Test
    void discardKeepsOldKnowledgeAndPublishReplaysInOrder() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:publish-order;DB_CLOSE_DELAY=-1", "sa", "");
        var service = new WikiIngestPublication(new TransactionTemplate(new DataSourceTransactionManager(ds)));
        List<String> changes = new ArrayList<>();
        service.begin(1L);
        assertTrue(service.stage(1L, () -> changes.add("delete old")));
        assertTrue(changes.isEmpty());
        service.discard(1L);
        service.publish(1L);
        assertTrue(changes.isEmpty());
        service.begin(1L);
        service.stage(1L, () -> changes.add("delete old"));
        service.stage(1L, () -> changes.add("save new"));
        service.publish(1L);
        assertEquals(List.of("delete old", "save new"), changes);
        assertFalse(service.stage(1L, () -> fail("batch must be closed")));
    }

    @Test
    void databaseFailureRollsBackBothDeletionAndNewWrites() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:publish-rollback;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE IF NOT EXISTS knowledge(id INT PRIMARY KEY, content VARCHAR(100))");
        jdbc.update("MERGE INTO knowledge KEY(id) VALUES(1, 'old knowledge')");
        var service = new WikiIngestPublication(new TransactionTemplate(new DataSourceTransactionManager(ds)));
        service.begin(42L);
        service.stage(42L, () -> jdbc.update("DELETE FROM knowledge WHERE id=1"));
        service.stage(42L, () -> jdbc.update("INSERT INTO knowledge VALUES(2, 'new knowledge')"));
        service.stage(42L, () -> { throw new IllegalStateException("simulated publish failure"); });
        assertThrows(IllegalStateException.class, () -> service.publish(42L));
        assertEquals("old knowledge", jdbc.queryForObject("SELECT content FROM knowledge WHERE id=1", String.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM knowledge WHERE id=2", Integer.class));
    }
}
