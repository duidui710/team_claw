package com.ciic.platform;

import java.util.*;
import static com.ciic.platform.CapabilityModels.*;

/** Serializes exact claims and old MCP mount claims before reserving their public address space. */
final class OperationClaims {
    private static final String MCP_NAMESPACE = "/mcp-servers";
    private final CapabilityCatalog catalog;

    OperationClaims(CapabilityCatalog catalog) {
        this.catalog = catalog;
    }

    static void distinct(List<Interface> interfaces) {
        var byPath = new HashMap<String, List<Interface>>();
        for (var iface : interfaces) {
            var siblings = byPath.computeIfAbsent(iface.path(), path -> new ArrayList<>());
            if (siblings.stream().anyMatch(other -> OperationScope.overlaps(other.operation(), iface.operation())))
                throw invalid("同一路径下的接口授权范围重叠");
            siblings.add(iface);
        }
    }

    void check(String capability, Snapshot snapshot, boolean reserve) {
        check(capability, snapshot, List.of(), reserve);
    }

    // The caller supplies immutable, validated route projections, not client-provided match predicates.
    void check(String capability, Snapshot snapshot, List<LegacyMcpRoute> mounts, boolean reserve) {
        var prefixes = mounts.stream().map(OperationClaims::mountPath).toList();
        if (new HashSet<>(prefixes).size() != prefixes.size()) throw conflict();
        var ordered = snapshot.interfaces().stream().sorted(Comparator.comparing(Interface::path)).toList();
        for (var iface : ordered)
            if (prefixes.stream().anyMatch(path -> GatewayInventory.prefixContains(path, iface.path()))) throw conflict();
        var locks = new TreeSet<String>();
        ordered.stream().map(i -> lockKey(i.path())).forEach(locks::add);
        prefixes.stream().map(OperationClaims::lockKey).forEach(locks::add);
        if (reserve) locks.forEach(this::lock);
        String current = reserve ? " FOR UPDATE" : "";
        for (String prefix : prefixes) checkMount(capability, prefix, current, reserve);
        for (var iface : ordered) {
            if (OpenAiModelsController.PATH.equals(iface.path()))
                throw new ApiException(409, "RESERVED_GATEWAY_PATH", "此公开路径用于查询已授权的模型");
            var containingMount = containingMount(iface.path());
            if (containingMount.isPresent() && foreignOwner("capability_mcp_mount_claim", capability,
                "path=?", current, containingMount.get())) throw conflict();
            var legacy = catalog.db.queryForList("SELECT capability_id FROM capability_path_claim WHERE path=?" + current,
                String.class, iface.path());
            if (!legacy.isEmpty() && !legacy.getFirst().equals(capability)) throw conflict();
            var claims = catalog.db.queryForList("SELECT capability_id,selector_json FROM capability_operation_claim WHERE path=?" + current,
                iface.path());
            for (var claim : claims) {
                if (!capability.equals(claim.get("capability_id")) && OperationScope.overlaps(iface.operation(),
                    OperationScope.decode((String) claim.get("selector_json")))) throw conflict();
            }
            if (reserve) {
                if (iface.operation() == null) {
                    if (legacy.isEmpty()) catalog.db.update("INSERT INTO capability_path_claim VALUES(?,?)", iface.path(), capability);
                } else {
                    String selector = encode(iface.operation());
                    catalog.db.update("""
                        INSERT INTO capability_operation_claim(path,selector_digest,capability_id,selector_json)
                        VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE selector_json=VALUES(selector_json)
                        """, iface.path(), catalog.vault.fingerprint(selector), capability, selector);
                }
            }
        }
    }

    /** Final first-publication check. Take the same ordered path locks as submission but never
     * recreate a missing lock or repair an unexpected occupancy record. */
    void requireReservedMounts(String capability,List<String> prefixes) {
        var ordered=prefixes.stream().sorted().toList();
        for(var prefix:ordered) {
            if(containingMount(prefix).filter(prefix::equals).isEmpty()
                || !List.of(prefix).equals(catalog.db.queryForList(
                    "SELECT path FROM capability_operation_path_lock WHERE path=? FOR UPDATE",String.class,prefix))) throw conflict();
        }
        for(var prefix:ordered) checkMount(capability,prefix," FOR UPDATE",false);
        if(!ordered.equals(catalog.db.queryForList("""
            SELECT path FROM capability_mcp_mount_claim WHERE capability_id=? ORDER BY path FOR UPDATE
            """,String.class,capability))) throw conflict();
    }

    private void checkMount(String capability, String prefix, String current, boolean reserve) {
        // ASCII binary collation: '/' sorts immediately before '0'. Scan just the base and its
        // segment descendants; sibling names (including a common string prefix) are independent.
        String paths = "(path=? OR (path>=? AND path<?))";
        if (foreignOwner("capability_path_claim", capability, paths, current, prefix, prefix+"/", prefix+"0")
            || foreignOwner("capability_operation_claim", capability, paths, current, prefix, prefix+"/", prefix+"0")
            || foreignOwner("capability_mcp_mount_claim", capability, "path=?", current, prefix)) throw conflict();
        if (reserve) catalog.db.update("INSERT INTO capability_mcp_mount_claim(path,capability_id) VALUES(?,?) "
            + "ON DUPLICATE KEY UPDATE path=VALUES(path)", prefix, capability);
    }

    private boolean foreignOwner(String table, String capability, String predicate, String current, String... paths) {
        Object[] args = Arrays.copyOf(paths, paths.length+1, Object[].class);
        args[paths.length] = capability;
        return !catalog.db.queryForList("SELECT capability_id FROM " + table + " WHERE " + predicate
            + " AND capability_id<>? LIMIT 1" + current, String.class, args).isEmpty();
    }

    private static String mountPath(LegacyMcpRoute route) {
        String path = route.publicPrefix();
        if (!Objects.equals(path, containingMount(path).orElse(null))) throw conflict();
        return path;
    }

    private static Optional<String> containingMount(String path) {
        if (!path.startsWith(MCP_NAMESPACE+"/")) return Optional.empty();
        int end = path.indexOf('/', MCP_NAMESPACE.length()+1);
        String mount = end < 0 ? path : path.substring(0, end);
        return mount.substring(MCP_NAMESPACE.length()+1).matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
            ? Optional.of(mount) : Optional.empty();
    }

    private static String lockKey(String path) {
        // Serialize newcomers in both directions when no claim rows exist yet. Other exact
        // paths retain their independent locks. All reservations take locks in sorted order.
        return containingMount(path).orElse(path);
    }

    private void lock(String path) {
        catalog.db.update("INSERT INTO capability_operation_path_lock(path) VALUES(?) ON DUPLICATE KEY UPDATE path=VALUES(path)", path);
    }

    void finish(String capability, Snapshot active) {
        finish(capability, active, List.of());
    }

    void finish(String capability, Snapshot active, List<LegacyMcpRoute> mounts) {
        var desiredMounts = new HashSet<>(mounts.stream().map(OperationClaims::mountPath).toList());
        var desired = new HashMap<String, Set<String>>();
        var wholePaths = new HashSet<String>();
        for (var iface : active.interfaces()) {
            if (iface.operation() == null) wholePaths.add(iface.path());
            else desired.computeIfAbsent(iface.path(), path -> new HashSet<>()).add(catalog.vault.fingerprint(encode(iface.operation())));
        }
        var claims = catalog.db.queryForList("SELECT path,selector_digest FROM capability_operation_claim WHERE capability_id=? ORDER BY path", capability);
        var prefixClaims = catalog.db.queryForList("SELECT path FROM capability_mcp_mount_claim WHERE capability_id=?", String.class, capability);
        var locks = new TreeSet<String>();
        prefixClaims.stream().map(OperationClaims::lockKey).forEach(locks::add);
        claims.stream().map(row -> lockKey((String) row.get("path"))).forEach(locks::add);
        desired.keySet().stream().map(OperationClaims::lockKey).forEach(locks::add);
        locks.forEach(this::lock);
        for (String path : prefixClaims)
            if (!desiredMounts.contains(path)) catalog.db.update(
                "DELETE FROM capability_mcp_mount_claim WHERE path=? AND capability_id=?", path, capability);
        for (var row : claims) {
            String path = (String) row.get("path");
            if (!desired.getOrDefault(path, Set.of()).contains(row.get("selector_digest")))
                catalog.db.update("DELETE FROM capability_operation_claim WHERE path=? AND selector_digest=? AND capability_id=?",
                    path, row.get("selector_digest"), capability);
        }
        for (String path : new TreeSet<>(desired.keySet())) {
            if (!wholePaths.contains(path)) catalog.db.update("DELETE FROM capability_path_claim WHERE path=? AND capability_id=?", path, capability);
        }
    }

    static ApiException conflict() {
        return new ApiException(409, "PATH_CONFLICT", "此公开路径的授权范围与其他接口重叠");
    }
}
