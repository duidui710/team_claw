package com.ciic.platform;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Wire allowlist for the read-only release dialogue. Does not identify or authorize a caller.
 * Only the separate release-probe admission may use this before contacting the business. */
final class LegacyMcpProbeMessages {
    static final String VERSION = "2024-11-05";
    static final int MAX_BYTES = 1024;
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final String CLIENT = "market-publication-probe";

    private LegacyMcpProbeMessages() {}

    static Map<String,Object> initialize(String id) {
        return Map.of("jsonrpc","2.0","id",id,"method","initialize","params",Map.of(
            "protocolVersion",VERSION,"capabilities",Map.of(),"clientInfo",Map.of("name",CLIENT,"version","1")));
    }

    static Map<String,Object> initialized() { return Map.of("jsonrpc","2.0","method","notifications/initialized"); }

    static Map<String,Object> list(String id) { return Map.of("jsonrpc","2.0","id",id,"method","tools/list"); }

    /** Re-encode a known message with only the validated correlation ID. Never relay the supplied bytes. */
    static Optional<byte[]> canonicalize(byte[] body) {
        if (body==null || body.length==0 || body.length>MAX_BYTES) return Optional.empty();
        try {
            var envelope = JSON.readTree(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString());
            if (!envelope.isObject() || !text(envelope,"jsonrpc","2.0") || !envelope.path("method").isString()) return Optional.empty();
            var id = envelope.path("id");
            boolean rpc = id.isString() && ID.matcher(id.asText()).matches();
            Map<String,Object> approved = switch (envelope.path("method").asText()) {
                case "initialize" -> rpc && fields(envelope,"jsonrpc","id","method","params")
                    && initialization(envelope.path("params")) ? initialize(id.asText()) : null;
                case "notifications/initialized" -> fields(envelope,"jsonrpc","method") ? initialized() : null;
                case "tools/list" -> rpc && fields(envelope,"jsonrpc","id","method") ? list(id.asText()) : null;
                default -> null;
            };
            return approved == null ? Optional.empty() : Optional.of(JSON.writeValueAsBytes(approved));
        } catch (CharacterCodingException | tools.jackson.core.JacksonException invalid) {
            return Optional.empty();
        }
    }

    private static boolean initialization(JsonNode params) {
        var info = params.path("clientInfo");
        return fields(params,"protocolVersion","capabilities","clientInfo") && text(params,"protocolVersion",VERSION)
            && fields(params.path("capabilities")) && fields(info,"name","version")
            && text(info,"name",CLIENT) && text(info,"version","1");
    }

    private static boolean text(JsonNode object,String name,String expected) {
        var value = object.path(name);
        return value.isString() && expected.equals(value.asText());
    }

    private static boolean fields(JsonNode object,String... expected) {
        return object.isObject() && new HashSet<>(object.propertyNames()).equals(Set.of(expected));
    }
}
