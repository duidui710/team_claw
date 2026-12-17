package com.ciic.platform;

import java.util.Map;
import java.util.Objects;
import static com.ciic.platform.CapabilityModels.*;

/** A published, scoped chat route can advance its guide without changing call permissions. */
final class CallGuidePublication {
    static final String PHASE = "UPDATE_CALL_GUIDE";
    static final String RESPONSE_HEADER = "higress.io/response-header-control-update";

    private CallGuidePublication() {}

    static boolean eligible(CapabilityCatalog catalog, Map<String,Object> capability, String revision, Snapshot next) {
        if (!"PUBLISHED".equals(capability.get("status"))
                || !(capability.get("active_revision_id") instanceof String previousId) || previousId.equals(revision)) return false;
        var previous = decode(catalog.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",
                String.class, previousId));
        if (!onlyThinkingChanged(previous, next)) return false;
        String iface = next.interfaces().getFirst().interfaceId();
        return ConsoleRouteOptions.get(catalog, previousId, iface).equals(ConsoleRouteOptions.get(catalog, revision, iface));
    }

    static boolean onlyThinkingChanged(Snapshot previous, Snapshot next) {
        if (previous.interfaces().size() != 1 || next.interfaces().size() != 1) return false;
        var before = previous.interfaces().getFirst();
        var after = next.interfaces().getFirst();
        return before.protocol() == CapturePlans.Protocol.MODEL && before.nativeAiProvider() == null && before.aiRouting() == null && before.operation() != null
                && !Objects.equals(before.chatThinking(), after.chatThinking())
                && before.equals(after.withChatThinking(before.chatThinking()));
    }

    static void apply(CapabilityNativeAdapter adapter, Map<String,Object> job, Runnable lease) {
        if (!"RELEASE".equals(job.get("kind"))) throw new IllegalStateException("Expected a release");
        if (adapter.catalog.db.queryForObject("SELECT COUNT(*) FROM capability_native_step WHERE job_id=?",
                Integer.class, job.get("id")) == 0) adapter.verifyCommittedBindings(job);
        var snapshot = decode(adapter.catalog.db.queryForObject("SELECT snapshot_json FROM capability_revision WHERE id=?",
                String.class, job.get("revision_id")));
        var iface = snapshot.interfaces().getFirst();
        adapter.guardAuthRuleOrder();
        new OperationCaptureNative(adapter).advanceRevision(job, iface, lease);
        adapter.step(job, "call-guide-revision:" + iface.interfaceId(), adapter.ingress + adapter.stable(iface),
                current -> target(adapter,job,current), false, lease);
    }

    static Map<String,Object> target(CapabilityNativeAdapter adapter, Map<String,Object> job, Map<String,Object> current) {
        if (current == null) throw drift();
        var target = adapter.copy(current);
        var annotations = adapter.map(adapter.map(target.get("metadata")).get("annotations"));
        if (!(annotations.get(RESPONSE_HEADER) instanceof String header)) throw drift();
        annotations.put(RESPONSE_HEADER, revisionHeader(header, job.get("previous_revision_id"), job.get("revision_id")));
        return target;
    }

    static String revisionHeader(String header, Object previous, Object revision) {
        var lines = header.split("\n", -1);
        int changed = 0;
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].equals("X-Platform-Revision " + previous)) continue;
            lines[i] = "X-Platform-Revision " + revision;
            changed++;
        }
        if (changed != 1) throw drift();
        return String.join("\n", lines);
    }

    private static ApiException drift() {
        return new ApiException(409, "NATIVE_DRIFT", "正式接口的版本标记已变化，请核对当前发布配置");
    }
}
