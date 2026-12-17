package vip.mate.wiki.service;

import org.springframework.stereotype.Service;

/**
 * Compatibility constants for legacy system-page code.
 *
 * <p>The overview/log scaffold was removed because those pages are excluded
 * from normal retrieval and add noise to the user-facing Wiki. Keep this
 * no-op service temporarily so older maintenance hooks remain binary/source
 * compatible without recreating the removed pages.</p>
 */
@Service
public class WikiScaffoldService {

    public static final String SYSTEM_PAGE_TYPE = "system";
    public static final String OVERVIEW_SLUG = "overview";
    public static final String LOG_SLUG = "log";

    /** System pages are no longer created. */
    @Deprecated(forRemoval = true)
    public void ensureScaffold(Long kbId) {
        // Intentionally empty.
    }
}
