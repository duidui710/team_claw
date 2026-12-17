package vip.mate.usercenter.authentication;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

@RestController
public class PortalLogoutController {
    private final CompanyLogout company;
    public PortalLogoutController(CompanyLogout company) { this.company = company; }

    @GetMapping(value = "/logout/company/callback", produces = MediaType.TEXT_HTML_VALUE)
    org.springframework.http.ResponseEntity<String> companyCallback(HttpServletRequest request,
            jakarta.servlet.http.HttpServletResponse response) {
        if (!company.enabled()) return org.springframework.http.ResponseEntity.notFound().build();
        new org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler()
                .logout(request, response, null);
        String script = "complete.js";
        return org.springframework.http.ResponseEntity.ok().body(
                "<!doctype html><html><head><meta charset=\"utf-8\"><title>退出完成</title></head>"
                + "<body><script src=\"" + script + "\" defer></script></body></html>");
    }

    @GetMapping(value = "/logout/company/complete.js", produces = "application/javascript")
    org.springframework.http.ResponseEntity<String> completeCompanyLogout() throws com.fasterxml.jackson.core.JsonProcessingException {
        if (!company.enabled()) return org.springframework.http.ResponseEntity.notFound().build();
        // An iframe only acknowledges local logout. Only a top-level return starts login again.
        String destination = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(company.landing());
        return org.springframework.http.ResponseEntity.ok().body(
                "if(window.top===window.self){window.location.replace(" + destination + ");}");
    }

    @GetMapping(value = "/logout/continue", produces = MediaType.TEXT_HTML_VALUE)
    String continueLogout(HttpServletRequest request) {
        CsrfToken csrf = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
        // Resolve from the browser URL, preserving a gateway prefix even when it is stripped upstream.
        String action = "../logout";
        String name = HtmlUtils.htmlEscape(csrf.getParameterName());
        String token = HtmlUtils.htmlEscape(csrf.getToken());
        String script = "continue.js";
        return """
                <!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
                <meta name="referrer" content="no-referrer"><title>正在退出</title></head>
                <body><form method="post" action="%s">
                <input type="hidden" name="%s" value="%s">
                <input type="hidden" name="portal" value="1">
                <button type="submit">继续退出</button></form>
                <script src="%s" defer></script></body></html>
                """.formatted(action, name, token, script);
    }

    @GetMapping(value = "/logout/continue.js", produces = "application/javascript")
    String submitLogout() {
        return "document.forms[0].submit();";
    }
}
