package vip.mate.auth.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import vip.mate.auth.model.LoginRequest;
import vip.mate.auth.model.LoginResponse;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.service.AuthService;
import vip.mate.auth.service.UserProvisioningService;
import vip.mate.common.result.R;
import vip.mate.exception.MateClawException;
import vip.mate.workspace.core.annotation.RequireGlobalAdmin;

import java.util.List;
import java.util.Map;

/**
 * 认证接口
 *
 * @author MateClaw Team
 */
@Tag(name = "认证管理")
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final UserProvisioningService userProvisioningService;

    @org.springframework.beans.factory.annotation.Value("${mateclaw.identity.mode:local}")
    private String identityMode = "local";

    @GetMapping("/config")
    public R<Map<String, Object>> configuration() {
        return R.ok(Map.of("mode", identityMode, "loginUrl", "/oauth2/authorization/user-center"));
    }

    @GetMapping("/csrf")
    public R<Map<String, String>> csrf(jakarta.servlet.http.HttpServletRequest request,
                                      jakarta.servlet.http.HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        var csrf = (org.springframework.security.web.csrf.CsrfToken) request.getAttribute(
                org.springframework.security.web.csrf.CsrfToken.class.getName());
        return R.ok(csrf == null ? Map.of() : Map.of("headerName", csrf.getHeaderName(), "token", csrf.getToken()));
    }

    @GetMapping("/me")
    public R<Map<String, Object>> me(Authentication authentication,
                                    jakarta.servlet.http.HttpServletRequest request,
                                    jakarta.servlet.http.HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        var user = authService.findByUsername(authentication.getName());
        if (user == null) throw new MateClawException(401, "用户不存在");
        String centerId = authentication.getPrincipal() instanceof vip.mate.auth.center.PortalOidcUser oidc
                ? oidc.getSubject() : "";
        if (authentication.getPrincipal() instanceof vip.mate.auth.center.PortalRenderPrincipal render) {
            centerId = render.credential().centerId();
        } else if (request.getAttribute("mateclaw.pat") instanceof vip.mate.auth.pat.PersonalAccessTokenEntity pat
                && pat.getCenterUserId() != null) {
            // This attribute is installed by the authenticated PAT filter;
            // client-supplied headers and parameters never identify a person.
            centerId = pat.getCenterUserId();
        }
        return R.ok(Map.of("userId", user.getId().toString(), "username", user.getUsername(),
                "nickname", user.getNickname() == null ? "" : user.getNickname(), "role", user.getRole(),
                "centerUserId", centerId, "mustChangePassword", Boolean.TRUE.equals(user.getMustChangePassword())));
    }

    @Operation(summary = "用户登录")
    @PostMapping("/login")
    public R<LoginResponse> login(@RequestBody LoginRequest request) {
        return R.ok(authService.login(request));
    }

    @PostMapping("/logout")
    public R<Void> logout(@RequestHeader(value = "Authorization", required = false) String authorization,
                          Authentication auth) {
        if (auth == null || authorization == null || !authorization.startsWith("Bearer "))
            throw new MateClawException(401, "请先登录");
        authService.logout(authorization.substring(7), auth.getName());
        return R.ok();
    }

    public record PasswordChangeRequest(String oldPassword, String newPassword) {}
    public record AccountStatusRequest(Boolean enabled) {}

    @PutMapping("/users/{id}/enabled")
    @RequireGlobalAdmin
    public R<Void> setUserEnabled(@PathVariable Long id, @RequestBody AccountStatusRequest body, Authentication auth) {
        if (body == null || body.enabled() == null) throw new MateClawException(400, "enabled is required");
        UserEntity me = auth == null ? null : authService.findByUsername(auth.getName());
        if (me == null) throw new MateClawException(401, "请先登录");
        if (id.equals(me.getId()) && !body.enabled()) throw new MateClawException(400, "不能停用当前管理员自己");
        authService.setUserEnabled(id, body.enabled());
        return R.ok();
    }

    @Operation(summary = "获取用户列表")
    @GetMapping("/users")
    @RequireGlobalAdmin
    public R<List<UserEntity>> listUsers() {
        return R.ok(authService.listUsers());
    }

    @Operation(summary = "创建用户")
    @PostMapping("/users")
    @RequireGlobalAdmin
    public R<UserEntity> createUser(@RequestBody UserEntity user) {
        return R.ok(userProvisioningService.createUserWithDefaultWorkspace(user));
    }

    @Operation(summary = "修改密码")
    @PutMapping("/users/{id}/password")
    public R<Void> changePassword(
            @PathVariable Long id,
            @RequestBody PasswordChangeRequest body,
            Authentication auth) {
        if (auth == null || body == null) throw new MateClawException(401, "请先登录");
        // Resolve user from the JWT principal — the {id} path segment is
        // informational. A user may only change their own password.
        UserEntity me = authService.findByUsername(auth.getName());
        if (me == null) {
            throw new MateClawException("err.auth.user_not_found", "用户不存在");
        }
        authService.changePassword(me.getId(), body.oldPassword(), body.newPassword());
        return R.ok();
    }
}
