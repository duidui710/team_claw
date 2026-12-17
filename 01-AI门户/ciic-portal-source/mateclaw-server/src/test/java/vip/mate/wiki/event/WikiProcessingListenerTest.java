package vip.mate.wiki.event;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.event.TransactionalEventListenerFactory;
import org.springframework.transaction.support.TransactionTemplate;
import vip.mate.wiki.WikiProperties;
import vip.mate.wiki.service.WikiProcessingService;

import static org.mockito.Mockito.*;

class WikiProcessingListenerTest {
    @Test
    void dispatchesAfterCommitOrOutsideTransactionButNeverAfterRollback() {
        var service = mock(WikiProcessingService.class);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(WikiProcessingService.class, () -> service);
            context.registerBean(WikiProperties.class);
            // Spring Boot registers this factory through transaction management.
            context.register(TransactionalEventListenerFactory.class, WikiProcessingListener.class);
            context.refresh();
            var dataSource = new DriverManagerDataSource("jdbc:h2:mem:wiki-dispatch", "sa", "");
            var transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));

            transaction.executeWithoutResult(status -> {
                context.publishEvent(new WikiProcessingEvent(this, 1L, 10L));
                verify(service, after(100).never()).processRawMaterial(1L);
            });
            verify(service, timeout(2000)).processRawMaterial(1L);

            transaction.executeWithoutResult(status -> {
                context.publishEvent(new WikiProcessingEvent(this, 2L, 10L));
                status.setRollbackOnly();
            });
            verify(service, after(100).never()).processRawMaterial(2L);

            context.publishEvent(new WikiProcessingEvent(this, 3L, 10L));
            verify(service, timeout(2000)).processRawMaterial(3L);
        }
    }
}
