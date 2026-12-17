package vip.mate.channel.web;

import io.jsonwebtoken.Claims;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.pat.PersonalAccessTokenEntity;
import vip.mate.auth.pat.PersonalAccessTokenService;
import vip.mate.auth.service.AuthService;

import java.util.Map;
import java.util.Optional;

/** Authenticates Talk Mode before an audio session can consume STT/LLM/TTS resources. */
@Slf4j
@Component
@RequiredArgsConstructor
public class TalkModeHandshakeInterceptor implements HandshakeInterceptor {

    public static final String USERNAME_ATTR = "mateclaw.talkUser";

    private final AuthService authService;
    private final PersonalAccessTokenService patService;

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        String token = UriComponentsBuilder.fromUri(request.getURI()).build()
                .getQueryParams().getFirst("token");
        String username = resolveUsername(token);
        if (username == null) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            log.warn("[TalkMode] Handshake rejected: missing or invalid token");
            return false;
        }
        attributes.put(USERNAME_ATTR, username);
        return true;
    }

    private String resolveUsername(String token) {
        if (token == null || token.isBlank()) return null;
        try {
            if (token.startsWith(PersonalAccessTokenService.PAT_PREFIX)) {
                Optional<PersonalAccessTokenEntity> maybe = patService.findActiveByPlaintext(token);
                if (maybe.isEmpty()) return null;
                UserEntity user = authService.findById(maybe.get().getUserId());
                return enabledUsername(user);
            }
            Claims claims = authService.parseClaims(token);
            if (claims == null) return null;
            return enabledUsername(authService.findByUsername(claims.getSubject()));
        } catch (Exception e) {
            return null;
        }
    }

    private static String enabledUsername(UserEntity user) {
        return user != null && Boolean.TRUE.equals(user.getEnabled()) && !Boolean.TRUE.equals(user.getMustChangePassword())
                ? user.getUsername() : null;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
        // no-op
    }
}
