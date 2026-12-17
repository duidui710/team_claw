package vip.mate.usercenter.authentication;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import vip.mate.usercenter.configuration.CenterProperties;

/** Browser logout handoff; never sends the IAM browser session through a server HTTP client. */
@Component
public class CompanyLogout {
    private final boolean enabled;
    private final String url;
    private final String origin;
    private final String landing;

    public CompanyLogout(CenterProperties properties,
            @Value("${user-center.company.logout-enabled:true}") boolean enabled,
            @Value("${user-center.company.logout-entity-id:}") String entityId,
            @Value("${user-center.company.logout-callback:}") String callback,
            @Value("${user-center.portal-logout-redirect:/login}") String landing) {
        this.enabled = enabled;
        this.landing = landing;
        if (!enabled) { this.url = null; this.origin = null; return; }
        if (!properties.company().enabled() || entityId.isBlank())
            throw new IllegalArgumentException("Company logout requires company authentication and an IAM entityId (company client_id)");
        URI base = URI.create(properties.company().baseUrl());
        URI target = URI.create(callback);
        URI destination = URI.create(landing);
        if (!"https".equals(base.getScheme()) || base.getHost() == null || base.getRawQuery() != null
                || base.getFragment() != null || base.getUserInfo() != null
                || !"https".equals(target.getScheme()) || target.getHost() == null
                || target.getUserInfo() != null || target.getFragment() != null || target.getRawQuery() != null
                || !target.getPath().endsWith("/logout/company/callback")
                || !"https".equals(destination.getScheme()) || destination.getHost() == null
                || !destination.getAuthority().equals(target.getAuthority()))
            throw new IllegalArgumentException("Company logout requires HTTPS IAM, callback and same-origin portal landing URLs");
        this.origin = base.getScheme() + "://" + base.getAuthority();
        this.url = properties.company().baseUrl().replaceAll("/$", "")
                + "/idp/profile/OAUTH2/Redirect/GLO?redirctToUrl=" + encode(callback)
                + "&redirectToLogin=true&entityId=" + encode(entityId);
    }
    public boolean enabled() { return enabled; }
    public String url() { return url; }
    public String origin() { return origin; }
    public String landing() { return landing; }
    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
}
