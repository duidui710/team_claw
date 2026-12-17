package vip.mate.memory.identity;

/**
 * Visibility scope for a memory row (workspace file, fact, recall).
 *
 * <ul>
 *   <li>{@link #PERSONAL} — only the matching {@code owner_key} can read it.
 *       Conversation-derived memory defaults here.</li>
 *   <li>{@link #TEAM} — members of the workspace encoded by {@code owner_key}
 *       can read it. Empty owner keys remain for legacy assistant config rows.</li>
 *   <li>{@link #GLOBAL} — always visible. Reserved for agent-creator preset
 *       facts.</li>
 * </ul>
 *
 * Stored as a plain string column ({@code scope}) rather than a DB enum so the
 * H2 / MySQL migrations stay dialect-neutral.
 *
 * @author MateClaw Team
 */
public final class MemoryScope {

    public static final String PERSONAL = "PERSONAL";
    public static final String TEAM = "TEAM";
    public static final String GLOBAL = "GLOBAL";

    private MemoryScope() {
    }

    /** A scope is non-personal when it is TEAM or GLOBAL; TEAM still requires workspace filtering. */
    public static boolean isShared(String scope) {
        return TEAM.equals(scope) || GLOBAL.equals(scope);
    }
}
