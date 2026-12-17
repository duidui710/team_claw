package com.ciic.platform;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
final class OpenAiModelsController {
    static final String PATH = "/v1/models";
    private final OpenAiModels models;

    OpenAiModelsController(OpenAiModels models) {
        this.models = models;
    }

    @GetMapping(value = PATH, produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> list(HttpServletRequest request) {
        var responseHeaders = new HttpHeaders();
        responseHeaders.setCacheControl("private, no-store");
        responseHeaders.setVary(List.of(HttpHeaders.AUTHORIZATION));

        try {
            String key = bearerKey(request);
            var entries = key == null ? null : models.forKey(key);
            if (entries == null) {
                responseHeaders.set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
                return ResponseEntity.status(401).headers(responseHeaders)
                    .body(error("A valid application API key is required.", "invalid_request_error", "invalid_api_key"));
            }
            return ResponseEntity.ok().headers(responseHeaders).body(Map.of("object", "list", "data", entries));
        } catch (DataAccessException unavailable) {
            return ResponseEntity.status(503).headers(responseHeaders)
                .body(error("The model directory is temporarily unavailable.", "server_error", "model_directory_unavailable"));
        }
    }

    private static String bearerKey(HttpServletRequest request) {
        var headers = request.getHeaders(HttpHeaders.AUTHORIZATION);
        if (!headers.hasMoreElements()) return null;
        String value = headers.nextElement();
        if (headers.hasMoreElements() || !value.startsWith("Bearer ")) return null;
        String key = value.substring("Bearer ".length());
        return key.length() >= 16 && key.length() <= 256
            && key.chars().noneMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c)) ? key : null;
    }

    private static Map<String, Object> error(String message, String type, String code) {
        return Map.of("error", Map.of("message", message, "type", type, "code", code));
    }
}
