package com.ciic.platform;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.websocket.DeploymentException;
import jakarta.websocket.server.ServerContainer;
import jakarta.websocket.server.ServerEndpointConfig;
import java.io.IOException;
import java.io.Serializable;
import java.net.URI;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/trial-permissions/{id}/websocket")
final class TrialWebSocketController {
    static final String BROWSER_PROTOCOL = "platform-trial.v1";
    private static final String TICKET_ATTRIBUTE = "platform.trial.websocket";
    private final TrialInvocation invocation;
    private final TrialWebSocketTransport transport;

    TrialWebSocketController(TrialInvocation invocation, TrialWebSocketTransport transport) {
        this.invocation = invocation;
        this.transport = transport;
    }

    record Request(String subprotocol, boolean acknowledged) {}
    private record Ticket(String token, String permit, String actor, String origin, String subprotocol,
                          boolean acknowledged, long expires) implements Serializable {}

    @PostMapping
    ResponseEntity<?> reserve(Authentication actor, @PathVariable String id, @RequestBody Request body,
                              HttpServletRequest request) {
        invocation.requireEnabled();
        var permission = permission(actor.getName(), id);
        String origin = origin(request.getHeader("Origin"));
        String subprotocol = body.subprotocol() == null ? "" : body.subprotocol().strip();
        if (!subprotocol.isEmpty() && !subprotocol.matches("[A-Za-z0-9!#$%&'*+.^_`|~-]{1,127}"))
            throw new ApiException(422, "INVALID_WEBSOCKET_SUBPROTOCOL", "子协议名称格式无效");
        long expires = Math.min(Instant.parse((String) permission.get("expiresAt")).toEpochMilli(),
                Instant.now().plusSeconds(20).toEpochMilli());
        String token = "trial-" + UUID.randomUUID();
        request.getSession(false).setAttribute(TICKET_ATTRIBUTE,
                new Ticket(token, id, actor.getName(), origin, subprotocol, body.acknowledged(), expires));
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(Map.of("data", Map.of("ticket", token)));
    }

    @GetMapping
    void upgrade(Authentication actor, @PathVariable String id, HttpServletRequest request, HttpServletResponse response)
            throws IOException, DeploymentException {
        if (!validHandshake(request)) throw new ApiException(400, "INVALID_WEBSOCKET_HANDSHAKE", "无效的 WebSocket 握手");
        var session = request.getSession(false);
        var offered = Arrays.stream(request.getHeader("Sec-WebSocket-Protocol").split(",")).map(String::strip).toList();
        if (session == null || !(session.getAttribute(TICKET_ATTRIBUTE) instanceof Ticket ticket)
                || !ticket.actor().equals(actor.getName()) || !ticket.permit().equals(id)
                || !ticket.origin().equals(request.getHeader("Origin")) || ticket.expires() <= System.currentTimeMillis()
                || !offered.contains(BROWSER_PROTOCOL) || !offered.contains(ticket.token()))
            throw new ApiException(403, "WEBSOCKET_TICKET_REQUIRED", "请从当前页面重新申请 WebSocket 试用");
        var server = request.getServletContext().getAttribute(ServerContainer.class.getName());
        if (!(server instanceof ServerContainer container))
            throw new ApiException(503, "WEBSOCKET_UNAVAILABLE", "WebSocket 试用暂不可用");
        permission(actor.getName(), id);
        session.removeAttribute(TICKET_ATTRIBUTE);

        var seat = invocation.acquireIntake();
        TrialWebSocketTransport.Relay relay;
        try {
            var dispatch = invocation.admit(actor.getName(), id, 0, ticket.acknowledged());
            relay = transport.connect(dispatch, seat, ticket.subprotocol());
        } catch (RuntimeException e) {
            seat.close();
            throw e;
        }
        try {
            var config = ServerEndpointConfig.Builder.create(TrialWebSocketTransport.Relay.class, request.getServletPath())
                    .subprotocols(List.of(BROWSER_PROTOCOL)).configurator(new ServerEndpointConfig.Configurator() {
                        @Override public <T> T getEndpointInstance(Class<T> endpoint) { return endpoint.cast(relay); }
                    }).build();
            container.upgradeHttpToWebSocket(request, response, config, Map.of());
            if (response.getStatus() != 101) relay.fail("DELIVERY_FAILED");
        } catch (IOException | DeploymentException | RuntimeException e) {
            relay.fail("DELIVERY_FAILED");
            throw e;
        }
    }

    private Map<String,Object> permission(String actor, String id) {
        var permission = invocation.permissions.get(actor, id);
        if (!actor.equals(permission.get("userId"))) throw new ApiException(404, "NOT_FOUND", "试用许可不存在");
        if(PublishedTrial.isPermit(permission)){
            if(!Boolean.TRUE.equals(permission.get("invocationAvailable")))throw PublishedTrial.unavailable();
            var entry=invocation.permissions.formalInterface(permission);
            if(!entry.protocol().realtime() && !(entry.protocol()==CapturePlans.Protocol.HTTP && "GET".equals(entry.probe().method())))
                throw new ApiException(422,"WEBSOCKET_TRIAL_PROTOCOL","当前正式接口不支持 WebSocket 试用");
            return permission;
        }
        var target = permission.get("trialGatewayRevisionId");
        if (target == null || !"ISSUED".equals(permission.get("state")))
            throw new ApiException(409, "TRIAL_TARGET_UNAVAILABLE", "请重新准备试用目标并申请许可");
        var protocols = invocation.catalog.db.queryForList(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(snapshot_json,'$.protocol')) FROM trial_gateway_revision WHERE id=?",
                String.class, target);
        if (protocols.size()!=1 || !Set.of("HTTP","OPENAI_REALTIME").contains(protocols.getFirst()))
            throw new ApiException(422, "WEBSOCKET_TRIAL_PROTOCOL", "WebSocket 试用适用于 HTTP 接口");
        return permission;
    }

    static String origin(String value) {
        try {
            URI uri = URI.create(value);
            if (uri.getHost() != null && uri.getUserInfo() == null && uri.getRawPath().isEmpty()
                    && uri.getRawQuery() == null && uri.getRawFragment() == null
                    && ("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()))) return value;
        } catch (NullPointerException | IllegalArgumentException ignored) { }
        throw new ApiException(403, "INVALID_ORIGIN", "试用请求来源无效");
    }

    static boolean validHandshake(HttpServletRequest request) {
        if (!"websocket".equalsIgnoreCase(request.getHeader("Upgrade"))
                || !"13".equals(request.getHeader("Sec-WebSocket-Version"))
                || request.getHeader("Sec-WebSocket-Protocol") == null) return false;
        String connection = request.getHeader("Connection");
        String key = request.getHeader("Sec-WebSocket-Key");
        if (connection == null || !Arrays.stream(connection.split(",")).anyMatch(v -> "upgrade".equalsIgnoreCase(v.strip()))
                || key == null || key.length() != 24) return false;
        try { return Base64.getDecoder().decode(key).length == 16; }
        catch (IllegalArgumentException ignored) { return false; }
    }
}
