package vip.mate.usercenter.authentication;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.HtmlUtils;
import vip.mate.usercenter.configuration.CenterProperties;
import vip.mate.usercenter.identity.IdentityService;

@RestController
public class UpstreamLoginController {
    private final Map<String, UpstreamIdentityProvider> providers;
    private final JdbcTemplate jdbc;
    private final IdentityService identities;
    private final CenterProperties properties;
    private final AuthenticationPolicy policy;
    private final boolean laboratory;
    private final SecureRandom random = new SecureRandom();

    public UpstreamLoginController(List<UpstreamIdentityProvider> providers, JdbcTemplate jdbc,
                                   IdentityService identities, CenterProperties properties,
                                   org.springframework.core.env.Environment environment,AuthenticationPolicy policy) {
        this.providers = providers.stream().collect(Collectors.toUnmodifiableMap(UpstreamIdentityProvider::id, Function.identity()));
        this.jdbc = jdbc; this.identities = identities; this.properties = properties;
        this.policy=policy;
        this.laboratory=environment.acceptsProfiles(org.springframework.core.env.Profiles.of("feishu-lab"));
        if(!laboratory && this.providers.keySet().stream().anyMatch(id->!id.equals("company"))) {
            throw new IllegalArgumentException("Only company authentication may be configured outside the explicit laboratory profile");
        }
    }

    @GetMapping(value = "/login", produces = MediaType.TEXT_HTML_VALUE)
    String login(HttpServletRequest request, HttpServletResponse response) throws IOException {
        // Transparent login: with exactly one enabled upstream there is nothing
        // to choose, so skip the interstitial page and start the upstream flow
        // right away. The page is still reachable via ?local=1 (center
        // administrators) and whenever several upstreams are configured.
        if (providers.size() == 1 && request.getParameter("local") == null) {
            initiate(providers.values().iterator().next(), request, response);
            return null;
        }
        CsrfToken csrf = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
        String hidden = "<input type=\"hidden\" name=\"" + escape(csrf.getParameterName()) + "\" value=\"" + escape(csrf.getToken()) + "\">";
        StringBuilder html = new StringBuilder("""
                <!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
                <meta name="viewport" content="width=device-width,initial-scale=1">
                <title>用户中心登录</title>
                <style>
                *{box-sizing:border-box}
                body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;padding:24px;
                background:linear-gradient(135deg,#0b2545 0%,#123a63 45%,#1d6fa5 100%);
                font-family:-apple-system,BlinkMacSystemFont,"PingFang SC","Microsoft YaHei",sans-serif;color:#0f172a}
                .card{width:100%;max-width:400px;background:#fff;border-radius:18px;padding:40px 34px 28px;
                box-shadow:0 24px 60px rgba(4,20,44,.35)}
                .brand{display:flex;align-items:center;gap:12px;margin-bottom:24px}
                .mark{width:36px;height:36px;border-radius:11px;position:relative;flex:0 0 auto;
                background:linear-gradient(135deg,#1d6fa5,#0b2545)}
                .mark::after{content:"";position:absolute;inset:10px;border:2px solid rgba(255,255,255,.92);border-radius:6px}
                h1{font-size:19px;margin:0;letter-spacing:.4px}
                .sub{font-size:12px;color:#64748b;margin:3px 0 0}
                .notice{font-size:12px;line-height:1.6;color:#92400e;background:#fffbeb;border:1px solid #fde68a;
                border-radius:10px;padding:10px 12px;margin:0 0 16px}
                .login-btn{width:100%;padding:12px 16px;font-size:15px;font-weight:600;color:#fff;border:0;
                border-radius:10px;cursor:pointer;background:linear-gradient(135deg,#1d6fa5,#0b2545);transition:.18s}
                .login-btn:hover{filter:brightness(1.12)}
                .hint{font-size:11px;color:#94a3b8;text-align:center;margin:14px 0 0}
                details{margin-top:22px;border-top:1px solid #e2e8f0;padding-top:14px}
                summary{font-size:13px;color:#475569;cursor:pointer;list-style:none}
                summary::-webkit-details-marker{display:none}
                summary::before{content:"▸ ";color:#94a3b8}
                details[open] summary::before{content:"▾ "}
                details form{margin-top:12px;display:grid;gap:10px}
                label{display:grid;gap:5px;font-size:12px;color:#64748b}
                input{padding:9px 11px;font-size:14px;color:#0f172a;border:1px solid #cbd5e1;border-radius:8px}
                input:focus{outline:none;border-color:#1d6fa5;box-shadow:0 0 0 3px rgba(29,111,165,.15)}
                .admin-btn{padding:10px 14px;font-size:14px;color:#334155;border:1px solid #cbd5e1;
                background:#f8fafc;border-radius:8px;cursor:pointer}
                .admin-btn:hover{background:#f1f5f9}
                </style></head><body><main class="card">
                <div class="brand"><span class="mark"></span><span><h1>用户中心</h1><p class="sub">统一身份认证 · 中智AI门户</p></span></div>
                """);
        if(laboratory) html.append("<p class=\"notice\">个人飞书历史实验；不代表公司认证或员工身份已经接通。</p>");
        if(providers.isEmpty()) html.append("<p class=\"notice\">公司统一认证尚未配置，暂时无法登录业务应用。请联系管理员完成接入。</p>");
        for (var provider : providers.values()) html.append("<form method=\"post\" action=\"").append(request.getContextPath()).append("/login/upstream/")
                .append(escape(provider.id())).append("\">").append(hidden)
                .append("<button class=\"login-btn\">").append(escape(provider.displayName())).append("登录</button></form>");
        html.append("<p class=\"hint\">登录成功后将自动返回 AI 门户</p>");
        html.append("<details><summary>中心管理员</summary><form method=\"post\" action=\"").append(request.getContextPath()).append("/center/session\">")
                .append(hidden).append("<label>管理员账号<input name=\"username\" autocomplete=\"username\" required></label>")
                .append("<label>密码<input type=\"password\" name=\"password\" autocomplete=\"current-password\" required></label>")
                .append("<button class=\"admin-btn\">登录管理</button></form></details>")
                .append("</main></body></html>");
        return html.toString();
    }

    @PostMapping("/login/upstream/{provider}")
    void begin(@PathVariable String provider, HttpServletRequest request, HttpServletResponse response) throws IOException {
        initiate(provider(provider), request, response);
    }

    /**
     * POST /center/session 由 Spring Security 处理；GET 只可能来自刷新、
     * 回退或重发，统一回到本地登录页，避免管理员停在 405 错误页。
     */
    @GetMapping("/center/session")
    void sessionEntry(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.sendRedirect(request.getContextPath() + "/login?local=1");
    }

    private void initiate(UpstreamIdentityProvider adapter, HttpServletRequest request,
                          HttpServletResponse response) throws IOException {
        String provider = adapter.id();
        long generation = policy.generation(provider);
        byte[] bytes = new byte[32]; random.nextBytes(bytes);
        String state = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        jdbc.update("""
                INSERT INTO uc_upstream_state(state_hash,provider,session_hash,purpose,expires_at,authentication_generation)
                VALUES (?,?,?,'LOGIN',?,?)
                """, SecretCipher.hash(state), provider, SecretCipher.hash(request.getSession().getId()),
                java.sql.Timestamp.from(java.time.Instant.now().plus(java.time.Duration.ofMinutes(5))), generation);
        response.sendRedirect(adapter.authorizeUrl(state));
    }

    @GetMapping("/login/upstream/{provider}/callback")
    void callback(@PathVariable String provider, @RequestParam String code, @RequestParam String state,
                  HttpServletRequest request, HttpServletResponse response) throws IOException {
        var adapter = provider(provider);
        long generation=policy.generation(provider);
        var session = request.getSession(false);
        if (session == null || state.length() > 200 || jdbc.update("""
                UPDATE uc_upstream_state SET consumed = true
                WHERE state_hash = ? AND provider = ? AND session_hash = ?
                AND purpose = 'LOGIN' AND consumed = false AND expires_at > CURRENT_TIMESTAMP AND authentication_generation=?
                """, SecretCipher.hash(state), provider, SecretCipher.hash(session.getId()),generation) != 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Login transaction expired or already consumed; start again");
        }
        var external = adapter.resolve(code);
        if (!provider.equals(external.provider()) || !adapter.identityDomain().equals(external.domain())) throw new IllegalStateException("Upstream identity provider/domain mismatch");
        var user = identities.verifiedExternal(external.provider(), external.domain(), external.subject(),
                external.unionId(), external.displayName(), external.email(), external.loginName());
        var principal = User.withUsername(user.id()).password("").roles("PERSON").build();
        var auth = UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities());
        var details = new HashMap<String, Object>(policy.evidence(user.id(),external,generation));
        if (external.verifiedAuthenticationTime() != null) details.put(AuthenticationPolicy.VERIFIED_AUTH_TIME, external.verifiedAuthenticationTime().getEpochSecond());
        auth.setDetails(details);
        new ChangeSessionIdAuthenticationStrategy().onAuthentication(auth, request, response);
        var context = SecurityContextHolder.createEmptyContext(); context.setAuthentication(auth);
        SecurityContextHolder.setContext(context);
        new HttpSessionSecurityContextRepository().saveContext(context, request, response);
        var saved = new HttpSessionRequestCache().getRequest(request, response);
        response.sendRedirect(saved == null ? "/" : resumeAuthorize(saved.getRedirectUrl()));
    }

    private String resumeAuthorize(String target) {
        if (target == null) return "/";
        try {
            URI issuer = URI.create(properties.issuer());
            URI saved = URI.create(target);
            String scheme = saved.getScheme();
            if (scheme != null && !"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) return "/";
            boolean relative = saved.getHost() == null && saved.getRawAuthority() == null && !saved.isAbsolute();
            boolean sameServer = relative || (issuer.getHost() != null && issuer.getHost().equalsIgnoreCase(saved.getHost())
                    && issuer.getPort() == saved.getPort());
            String authorizePath = issuer.getPath() + "/oauth2/authorize";
            if (!sameServer || !authorizePath.equals(saved.getPath())) return "/";
            String query = saved.getRawQuery();
            return properties.issuer() + "/oauth2/authorize" + (query == null ? "" : "?" + query);
        } catch (IllegalArgumentException e) {
            return "/";
        }
    }

    private UpstreamIdentityProvider provider(String id) {
        var provider = providers.get(id);
        if (provider == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown authentication source");
        return provider;
    }
    private static String escape(String text) { return HtmlUtils.htmlEscape(text); }
}
