package vip.mate.agent.context;

/**
 * Carries the request-scoped web-search availability preference into graph
 * initialization. Enabling it makes the tool available; it does not require
 * the model to call the tool.
 */
public final class WebSearchModeHolder {

    private static final ThreadLocal<Boolean> HOLDER = new ThreadLocal<>();

    private WebSearchModeHolder() {
    }

    public static void set(boolean enabled) {
        HOLDER.set(enabled);
    }

    public static boolean isEnabled() {
        return Boolean.TRUE.equals(HOLDER.get());
    }

    /** Distinguishes an explicitly disabled chat turn from legacy/non-chat callers. */
    public static boolean isConfigured() {
        return HOLDER.get() != null;
    }

    public static void clear() {
        HOLDER.remove();
    }

}
