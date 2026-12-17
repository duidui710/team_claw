package vip.mate.wiki.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** Buffers generated DB writes until an entire material has been prepared successfully. */
@Service
@RequiredArgsConstructor
public class WikiIngestPublication {
    private final TransactionTemplate transactionTemplate;
    private final ConcurrentHashMap<Long, List<Runnable>> pending = new ConcurrentHashMap<>();

    public void begin(Long rawId) {
        if (pending.putIfAbsent(rawId, new CopyOnWriteArrayList<>()) != null)
            throw new IllegalStateException("Material already has a pending publication");
    }

    public boolean stage(Long rawId, Runnable action) {
        List<Runnable> actions = pending.get(rawId);
        if (actions == null) return false;
        actions.add(action);
        return true;
    }

    public void publish(Long rawId) {
        // Remove before replay: re-entered save helpers now perform real writes.
        List<Runnable> actions = pending.remove(rawId);
        if (actions != null) transactionTemplate.executeWithoutResult(status -> actions.forEach(Runnable::run));
    }

    public void discard(Long rawId) { pending.remove(rawId); }
}
