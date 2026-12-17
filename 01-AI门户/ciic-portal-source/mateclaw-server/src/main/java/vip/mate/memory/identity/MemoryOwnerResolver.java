package vip.mate.memory.identity;

import org.springframework.stereotype.Component;
import vip.mate.agent.context.ChatOrigin;

/**
 * Resolves the {@code owner_key} that conversation-derived memory should be
 * attributed to, from the request's {@link ChatOrigin}.
 *
 * <p>The key is a prefixed string so a single agent shared across surfaces
 * keeps every subject's memory separate:
 * <ul>
 *   <li>Web console  → {@code user:<requesterId>|workspace:<id>}</li>
 *   <li>IM channels  → {@code <channelType>:<senderId>|workspace:<id>}</li>
 *   <li>WebChat / 3rd-party API → {@code api:<visitorId|endUserId>}</li>
 *   <li>Cron / system / unknown → {@link #SYSTEM_OWNER}</li>
 * </ul>
 *
 * {@link #resolveGlobal(ChatOrigin)} returns the same identity without the
 * workspace suffix for stable cross-workspace preferences.
 *
 * The cron/system fallback is deliberate: it keeps unattributed writes out of
 * any real user's PERSONAL bucket (which would otherwise be a black hole that
 * nobody can read) — such writes are expected to be TEAM-scoped instead.
 *
 * @author MateClaw Team
 */
@Component
public class MemoryOwnerResolver {

    /** Owner key used for cron-triggered and identity-less invocations. */
    public static final String SYSTEM_OWNER = "system";
    private static final String WORKSPACE_SEPARATOR = "|workspace:";
    private static final String WORKSPACE_SHARED_PREFIX = "workspace:";

    /**
     * Resolve the owner key for the given origin. Never returns null; falls
     * back to {@link #SYSTEM_OWNER} when no usable identity is present.
     */
    public String resolve(ChatOrigin origin) {
        String globalOwner = resolveGlobal(origin);
        if (SYSTEM_OWNER.equals(globalOwner)) {
            return SYSTEM_OWNER;
        }
        return workspacePersonalOwner(globalOwner, origin != null ? origin.workspaceId() : null);
    }

    /**
     * Resolve the cross-workspace personal owner. This bucket stores stable
     * preferences such as display name, language and response style.
     */
    public String resolveGlobal(ChatOrigin origin) {
        if (origin == null || origin.cronOrigin()) {
            return SYSTEM_OWNER;
        }
        String requester = origin.requesterId();
        if (requester == null || requester.isBlank() || SYSTEM_OWNER.equals(requester)) {
            return SYSTEM_OWNER;
        }
        String channel = origin.channelType();
        if (channel == null || channel.isBlank() || "web".equals(channel)) {
            // Web console (or a degraded origin with no channel): the requester
            // id is already the MateClaw username.
            return resolveWebUser(requester);
        }
        // IM / api origins: the requester id is the external sender id; prefix
        // with the channel type so two platforms can't collide on the same id.
        return channel + ":" + requester;
    }

    /**
     * Resolve the PERSONAL memory owner for an authenticated web-console user.
     * Keeping this formatting here ensures REST memory views address the same
     * bucket as chat-origin writes.
     */
    public String resolveWebUser(String username) {
        return resolveWebUserGlobal(username);
    }

    /** Resolve the current workspace's private bucket for a web user. */
    public String resolveWebUser(String username, Long workspaceId) {
        return workspacePersonalOwner(resolveWebUserGlobal(username), workspaceId);
    }

    /** Resolve a web user's cross-workspace personal bucket. */
    public String resolveWebUserGlobal(String username) {
        if (username == null || username.isBlank() || SYSTEM_OWNER.equals(username)) {
            return SYSTEM_OWNER;
        }
        return "user:" + username;
    }

    /** Add workspace isolation to a real personal owner key. */
    public static String workspacePersonalOwner(String globalOwnerKey, Long workspaceId) {
        if (globalOwnerKey == null || globalOwnerKey.isBlank()
                || SYSTEM_OWNER.equals(globalOwnerKey) || workspaceId == null) {
            return globalOwnerKey;
        }
        return globalOwnerKey(globalOwnerKey) + WORKSPACE_SEPARATOR + workspaceId;
    }

    /** Return the cross-workspace owner encoded in a workspace-private key. */
    public static String globalOwnerKey(String ownerKey) {
        if (ownerKey == null) {
            return null;
        }
        int separator = ownerKey.lastIndexOf(WORKSPACE_SEPARATOR);
        return separator >= 0 ? ownerKey.substring(0, separator) : ownerKey;
    }

    /** Extract the workspace id encoded in a workspace-private key. */
    public static Long workspaceId(String ownerKey) {
        if (ownerKey == null) {
            return null;
        }
        int separator = ownerKey.lastIndexOf(WORKSPACE_SEPARATOR);
        if (separator < 0) {
            return null;
        }
        try {
            return Long.parseLong(ownerKey.substring(separator + WORKSPACE_SEPARATOR.length()));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    /** Owner key used by TEAM rows shared only inside one workspace. */
    public static String workspaceSharedOwner(Long workspaceId) {
        return workspaceId == null ? null : WORKSPACE_SHARED_PREFIX + workspaceId;
    }
}
