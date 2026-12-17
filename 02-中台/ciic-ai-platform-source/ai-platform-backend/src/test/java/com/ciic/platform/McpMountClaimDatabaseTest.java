package com.ciic.platform;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import static com.ciic.platform.CapabilityModels.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="RUN_CAPTURE_PLAN_DB_TEST", matches="true")
class McpMountClaimDatabaseTest {
    private static final Snapshot EMPTY = new Snapshot(List.of());
    private final String service = "mcp-" + UUID.randomUUID();
    private final LegacyMcpRoute route = mount(service);
    private final List<LegacyMcpRoute> mounts = List.of(route);
    private final String path = route.publicPrefix();
    private OperationClaims claims;
    private TransactionTemplate tx;

    @BeforeEach void migrate() {
        String url = System.getenv("CAPTURE_TEST_DB_URL");
        assertTrue(url != null && url.matches("jdbc:mysql://127\\.0\\.0\\.1:[1-9][0-9]{0,4}/ai_platform_plan_review_[a-f0-9]+\\?serverTimezone=UTC"),
            "An isolated local SQL fixture is required");
        var source = new DriverManagerDataSource(url, System.getenv("CAPTURE_TEST_USER"), System.getenv("CAPTURE_TEST_PASSWORD"));
        Flyway.configure().dataSource(source).load().migrate();
        var manager = new DataSourceTransactionManager(source);
        tx = new TransactionTemplate(manager);
        claims = new OperationClaims(new CapabilityCatalog(new JdbcTemplate(source),
            new KeyVault("a".repeat(64),"b".repeat(64)), null, manager));
    }

    private static LegacyMcpRoute mount(String service) {
        return LegacyMcpRoute.forPublication(service,"/internal/events","/events");
    }

    private static Snapshot exact(String path, boolean scoped) {
        var iface = new Interface("iface","endpoint",path,CapturePlans.Protocol.HTTP,"upstream","/endpoint",null);
        return new Snapshot(List.of(scoped ? iface.withOperation(new OperationScope("POST",null,null)) : iface));
    }

    private void reserve(String owner, Snapshot exact, List<LegacyMcpRoute> mounts) {
        tx.executeWithoutResult(status -> claims.check(owner,exact,mounts,true));
    }

    private void rejects(Runnable test) {
        assertEquals("PATH_CONFLICT",assertThrows(ApiException.class,test::run).code);
    }

    @Test void completeMountBlocksBaseAndDescendantsButNotSiblingNames() {
        reserve("mount-owner",EMPTY,mounts);
        for (String exact : List.of(path,path+"/events",path+"/messages/send")) {
            rejects(() -> reserve("another-owner",exact(exact,false),List.of()));
            rejects(() -> reserve("another-owner",exact(exact,true),List.of()));
        }
        rejects(() -> reserve("another-owner",EMPTY,mounts));
        rejects(() -> reserve("mount-owner",exact(path+"/messages",false),mounts));
        reserve("another-owner",exact(path+"-neighbor/messages",false),List.of());
        reserve("another-owner",EMPTY,List.of(mount(service+"-other")));
        reserve("another-owner",exact("/mcp-servers",false),List.of());
    }

    @Test void existingExactOrOperationClaimPreventsPrefixReservationInReverseOrder() {
        reserve("exact-owner",exact(path+"/messages/send",false),List.of());
        rejects(() -> reserve("prefix-owner",EMPTY,mounts));
        var scopedMount = mount(service+"-scoped");
        reserve("scoped-owner",exact(scopedMount.publicPrefix()+"/messages",true),List.of());
        rejects(() -> reserve("prefix-owner",EMPTY,List.of(scopedMount)));
    }

    @Test void terminalReconciliationKeepsActiveMountAndReleasesOnlyStagedOrOfflineMounts() {
        var staged = mount(service+"-staged");
        reserve("owner",EMPTY,List.of(route,staged));
        tx.executeWithoutResult(status -> claims.finish("owner",EMPTY,mounts));
        rejects(() -> reserve("other",exact(path+"/events",true),List.of()));
        reserve("other",exact(staged.publicPrefix()+"/messages",true),List.of());
        tx.executeWithoutResult(status -> claims.finish("owner",EMPTY,List.of()));
        reserve("other",EMPTY,mounts);
    }

    @Test void simultaneousExactAndMountOnSameFreshPrefixHaveExactlyOneWinner() throws Exception {
        for (boolean firstIsMount : List.of(true,false)) {
            var fresh = mount(service+(firstIsMount?"-first-prefix":"-first-exact"));
            var mount = List.of(fresh);
            var exact = exact(fresh.publicPrefix()+"/messages",!firstIsMount);
            var staged = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var entered = new CountDownLatch(1);
            try (var tasks = Executors.newVirtualThreadPerTaskExecutor()) {
                var first = tasks.submit(() -> tx.executeWithoutResult(status -> {
                    claims.check("winner",firstIsMount?EMPTY:exact,firstIsMount?mount:List.of(),true);
                    staged.countDown();
                    await(release);
                }));
                try {
                    await(staged);
                    var second = tasks.submit(() -> {
                        entered.countDown();
                        reserve("loser",firstIsMount?exact:EMPTY,firstIsMount?List.of():mount);
                    });
                    await(entered);
                    assertThrows(TimeoutException.class,() -> second.get(200,TimeUnit.MILLISECONDS));
                    release.countDown();
                    first.get(8,TimeUnit.SECONDS);
                    var rejection = assertThrows(ExecutionException.class,() -> second.get(8,TimeUnit.SECONDS));
                    assertEquals("PATH_CONFLICT",assertInstanceOf(ApiException.class,rejection.getCause()).code);
                } finally {
                    release.countDown();
                }
            }
        }
    }

    private static void await(CountDownLatch signal) {
        try {
            assertTrue(signal.await(8,TimeUnit.SECONDS),"transaction synchronization did not arrive");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }
}
