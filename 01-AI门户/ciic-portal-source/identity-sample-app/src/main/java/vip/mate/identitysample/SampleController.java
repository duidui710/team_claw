package vip.mate.identitysample;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.HtmlUtils;
import vip.mate.identityclient.IdentityClient;

@RestController
public class SampleController {
    private final IdentityClient client;
    private final SampleUsers users;
    private final JdbcTemplate jdbc;
    private final SampleDirectoryConsumer consumer;
    public SampleController(IdentityClient client,SampleUsers users,JdbcTemplate jdbc,SampleDirectoryConsumer consumer) {
        this.client=client;this.users=users;this.jdbc=jdbc;this.consumer=consumer;
    }
    @GetMapping(value="/login",produces=MediaType.TEXT_HTML_VALUE)
    String login() {
        return "<!doctype html><html lang=\"zh-CN\"><meta charset=\"utf-8\"><title>独立应用登录</title><h1>第二个独立应用</h1><p>通过用户中心登录，使用本应用自己的权限。</p><a href=\"/oauth2/authorization/user-center\">用户中心登录</a></html>";
    }
    @GetMapping(value="/access-pending",produces=MediaType.TEXT_HTML_VALUE)
    String pending() {
        return "<!doctype html><html lang=\"zh-CN\"><meta charset=\"utf-8\"><title>未完成登录</title><h1>本次登录未完成</h1><p>请确认中心身份有效，且管理员已授予本应用访问资格；身份服务故障时可稍后重试。</p><a href=\"/login\">返回登录</a></html>";
    }
    @GetMapping(value="/",produces=MediaType.TEXT_HTML_VALUE)
    String home(@AuthenticationPrincipal OidcUser user,HttpServletRequest request) {
        var local=users.find(user.getSubject()).orElseThrow();
        CsrfToken csrf=(CsrfToken)request.getAttribute(CsrfToken.class.getName());
        return "<!doctype html><html lang=\"zh-CN\"><meta charset=\"utf-8\"><title>独立应用</title><h1>第二个独立应用</h1>"
                +"<p>姓名："+escape(user.getFullName()==null?user.getName():user.getFullName())+"</p><p>中心用户 ID："+escape(user.getSubject())
                +"</p><p>本地角色："+escape(local.role())+"</p><p><a href=\"/api/directory/users\">授权人员目录</a> · <a href=\"/api/directory/orgs\">授权组织目录</a> · <a href=\"/api/me\">当前身份</a></p>"
                +"<form action=\"/logout\" method=\"post\"><input type=\"hidden\" name=\""+escape(csrf.getParameterName())+"\" value=\""+escape(csrf.getToken())+"\"><button>退出本应用</button></form></html>";
    }
    @GetMapping("/api/me") Object me(@AuthenticationPrincipal OidcUser user) {
        var local=users.find(user.getSubject()).orElseThrow();
        return Map.of("id",local.id(),"centerUserId",local.centerId(),"role",local.role(),"displayName",user.getFullName()==null?user.getName():user.getFullName());
    }
    @GetMapping("/api/directory/users") Object directoryUsers() { return client.users(); }
    @GetMapping("/api/directory/orgs") Object directoryOrganizations() { return client.organizations(); }
    @GetMapping("/api/admin/overview") Object admin() {
        return Map.of("application","identity-sample","localUsers",jdbc.queryForObject("SELECT count(*) FROM sample_user",Long.class));
    }
    @GetMapping("/api/admin/sync") Object sync() { return consumer.status(); }
    @PostMapping("/api/admin/sync/retry") Object retrySync() { consumer.retry();return consumer.status(); }
    @ExceptionHandler(IdentityClient.Unavailable.class)
    ResponseEntity<?> unavailable() { return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error","identity_temporarily_unavailable")); }
    private static String escape(String value) { return HtmlUtils.htmlEscape(value); }
}
