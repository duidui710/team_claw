package vip.mate.llm.failover;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import vip.mate.llm.event.ModelConfigChangedEvent;
import vip.mate.llm.model.ModelProtocol;
import vip.mate.llm.model.ModelProviderEntity;
import vip.mate.llm.repository.ModelProviderMapper;
import vip.mate.llm.service.ModelProviderService;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;

/** Runs startup, configuration and manual probes. Only transient probe failures self-heal. */
@Slf4j
@Component
public class ProviderInitProbe {

    private static final long BATCH_TIMEOUT_MS = 10_000L;
    private static final int[] RETRY_SECONDS = {5, 15, 30};
    private static final int RECOVERY_SECONDS = 300;
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2,
            Thread.ofPlatform().daemon().name("provider-recovery-", 0).factory());

    // Guarded by pool. An older HTTP result must never overwrite a new manual check,
    // a configuration change or a runtime eviction. Do not retain provider credentials.
    private record Run(String id, AvailableProviderPool.RemovalReason previous) {}
    private final Map<String, Run> current = new java.util.HashMap<>();
    private long configurationVersion;

    private final ModelProviderMapper providerMapper;
    private final ModelProviderService providerService;
    private final AvailableProviderPool pool;
    private final Map<ModelProtocol, ProviderProbeStrategy> strategies;

    /**
     * RFC-073: providers we've made a probe decision for (success / fail /
     * unsupported protocol). Lets the UI distinguish "still booting" from
     * "probed and removed" without inventing a parallel state machine.
     * Monotonic — entries are never removed; re-probing simply re-asserts.
     */
    private final Set<String> probedProviderIds = ConcurrentHashMap.newKeySet();

    public ProviderInitProbe(ModelProviderMapper providerMapper,
                             ModelProviderService providerService,
                             AvailableProviderPool pool,
                             List<ProviderProbeStrategy> probeStrategies) {
        this.providerMapper = providerMapper;
        this.providerService = providerService;
        this.pool = pool;
        Map<ModelProtocol, ProviderProbeStrategy> map = new EnumMap<>(ModelProtocol.class);
        for (ProviderProbeStrategy s : probeStrategies) {
            ProviderProbeStrategy prev = map.put(s.supportedProtocol(), s);
            if (prev != null) {
                throw new IllegalStateException("Duplicate ProviderProbeStrategy for protocol "
                        + s.supportedProtocol() + ": " + prev.getClass().getSimpleName()
                        + " vs " + s.getClass().getSimpleName());
            }
        }
        this.strategies = map;
    }

    @jakarta.annotation.PreDestroy
    public void stop() {
        scheduler.shutdownNow();
    }

    void schedule(Runnable task, int seconds) {
        if (!scheduler.isShutdown()) scheduler.schedule(task, seconds, TimeUnit.SECONDS);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        log.info("[ProviderInitProbe] startup scheduled in 15s");
        schedule(() -> runBatch(true, 0), 15);
    }

    @Async
    @EventListener(ModelConfigChangedEvent.class)
    public void onModelConfigChanged(ModelConfigChangedEvent event) {
        probeAllConfigured();
    }

    public void probeAllConfigured() {
        long version;
        synchronized (pool) {
            // Also invalidate pending/in-flight checks for providers just deleted or disabled.
            current.clear();
            version = ++configurationVersion;
        }
        runBatch(false, version);
    }

    private void runBatch(boolean startup, long version) {
        synchronized (pool) {
            if (version != configurationVersion) return;
        }
        List<ModelProviderEntity> providers;
        try {
            providers = listConfiguredProviders();
        } catch (RuntimeException ex) {
            log.warn("[ProviderInitProbe] cannot load provider list ({}), retry in {}s",
                    ex.getClass().getSimpleName(), RECOVERY_SECONDS);
            schedule(() -> runBatch(startup, version), RECOVERY_SECONDS);
            return;
        }
        if (providers.isEmpty()) return;
        ExecutorService executor = Executors.newFixedThreadPool(Math.min(providers.size(), 8),
                Thread.ofPlatform().daemon().name("provider-init-probe-", 0).factory());
        Map<Run, Future<ProbeResult>> futures = new java.util.LinkedHashMap<>();
        try {
            for (ModelProviderEntity provider : providers) {
                String id = provider.getProviderId();
                Run run;
                synchronized (pool) {
                    if (version != configurationVersion) return;
                    if (current.containsKey(id)) continue;
                    if (startup && (pool.lastRemoval(id) != null || pool.contains(id))) continue;
                    run = begin(id);
                }
                futures.put(run, executor.submit(() -> check(provider)));
            }
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(BATCH_TIMEOUT_MS);
            for (var entry : futures.entrySet()) {
                Run run = entry.getKey();
                ProbeResult result;
                try {
                    result = entry.getValue().get(Math.max(0L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                } catch (TimeoutException ex) {
                    entry.getValue().cancel(true);
                    result = new ProbeResult(false, BATCH_TIMEOUT_MS, "probe timed out", 0, null, true);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (ExecutionException ex) {
                    result = ProbeResult.fail(0, "probe execution failed");
                }
                complete(run, result, 1, startup ? "startup" : "batch");
            }
            log.info("[ProviderInitProbe] checked={} inPool={}", futures.size(),
                    pool.snapshot().values().stream().filter(java.util.Objects::isNull).count());
        } finally {
            executor.shutdownNow();
        }
    }

    private Run begin(String id) {
        synchronized (pool) {
            Run run = new Run(id, pool.lastRemoval(id));
            current.put(id, run);
            return run;
        }
    }

    private boolean stillCurrent(Run run) {
        synchronized (pool) {
            return current.get(run.id()) == run && pool.lastRemoval(run.id()) == run.previous();
        }
    }

    private ProbeResult check(ModelProviderEntity provider) {
        try {
            ProviderProbeStrategy strategy = strategies.get(resolveProtocol(provider));
            // Preserve legacy behavior for protocols that do not support probes.
            return strategy == null ? ProbeResult.ok(0) : strategy.probe(provider);
        } catch (RuntimeException ex) {
            return ProbeResult.fail(0, "probe failed: " + ex.getClass().getSimpleName());
        }
    }

    private void complete(Run run, ProbeResult result, int attempt, String source) {
        String id = run.id();
        int delay = 0;
        synchronized (pool) {
            if (!stillCurrent(run)) return;
            if (result.success()) {
                pool.add(id);
            } else {
                pool.remove(id, AvailableProviderPool.RemovalSource.INIT_PROBE, result.errorMessage());
                if ((result.httpStatus() == 400 || result.transientFailure()) && attempt <= RETRY_SECONDS.length) {
                    delay = RETRY_SECONDS[attempt - 1];
                } else if (result.transientFailure()) {
                    delay = RECOVERY_SECONDS;
                }
                if (delay > 0) {
                    Run next = begin(id);
                    schedule(() -> recover(next, attempt + 1), delay);
                }
            }
            probedProviderIds.add(id);
        }
        String details = "provider={} source={} attempt={} status={} latencyMs={} requestId={} nextSeconds={} cause={}";
        var logger = result.success() ? log.atInfo() : log.atWarn();
        logger.log("[ProviderInitProbe] " + (result.success() ? "OK " : "FAIL ") + details,
                id, source, attempt, result.httpStatus() == 0 ? "-" : result.httpStatus(),
                result.latencyMs(), result.requestId() == null ? "-" : result.requestId(), delay, diagnostic(result));
    }

    private static String diagnostic(ProbeResult result) {
        if (result.success()) return "-";
        if (result.transportFailure()) return "transport-or-timeout";
        return switch (result.httpStatus()) {
            case 200 -> "invalid-response";
            case 400 -> "bad-request";
            case 401, 403 -> "authentication-or-permission";
            case 429 -> "rate-limit";
            default -> result.httpStatus() > 0 ? "http-error" : "probe-error";
        };
    }

    private void recover(Run run, int attempt) {
        if (!stillCurrent(run)) return;
        try {
            ModelProviderEntity provider = providerMapper.selectById(run.id());
            if (provider == null || !Boolean.TRUE.equals(provider.getEnabled())
                    || !providerService.isProviderConfigured(run.id()) || !stillCurrent(run)) return;
            complete(run, check(provider), attempt, "retry");
        } catch (RuntimeException ex) {
            log.warn("[ProviderInitProbe] cannot reload provider={} ({})", run.id(), ex.getClass().getSimpleName());
            schedule(() -> recover(run, attempt), RECOVERY_SECONDS);
        }
    }

    /** Manual checks supersede pending retries and can recover a previously evicted provider. */
    public ProbeResult probeOne(String providerId) {
        if (!StringUtils.hasText(providerId)) return ProbeResult.fail(0, "providerId is blank");
        ModelProviderEntity provider = providerMapper.selectById(providerId);
        if (provider == null) return ProbeResult.fail(0, "provider not found: " + providerId);
        Run run = begin(providerId);
        ProbeResult result = Boolean.TRUE.equals(provider.getEnabled()) && providerService.isProviderConfigured(providerId)
                ? check(provider) : ProbeResult.fail(0, "provider disabled or not configured");
        complete(run, result, 1, "manual");
        return result;
    }

    /** Distinguish the startup window from a failed probe. */
    public boolean hasBeenProbed(String providerId) {
        return providerId != null && probedProviderIds.contains(providerId);
    }

    private List<ModelProviderEntity> listConfiguredProviders() {
        // RFC-074: skip rows the user hasn't opted into — no point spending
        // probe budget on disabled built-ins (Ollama / LM Studio / etc.) that
        // wouldn't show up in the dropdown anyway.
        return providerMapper.selectList(null).stream()
                .filter(p -> Boolean.TRUE.equals(p.getEnabled()))
                .filter(p -> providerService.isProviderConfigured(p.getProviderId()))
                .toList();
    }

    private static ModelProtocol resolveProtocol(ModelProviderEntity provider) {
        return ModelProtocol.fromChatModel(provider.getChatModel());
    }
}
