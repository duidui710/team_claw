package com.ciic.platform;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.assertThat;

class LegacyMcpProbeMessagesTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String ID = "3d275a62-48e0-41b3-8bfa-5dd0d02b9096";
    private static final String LIST = "{\"jsonrpc\":\"2.0\",\"id\":\"%s\",\"method\":\"tools/list\"}".formatted(ID);

    @Test void admitsOnlyTheExistingReadinessDialogueAndPreservesCorrelation() {
        for (var message : List.of(LegacyMcpProbeMessages.initialize(ID), LegacyMcpProbeMessages.initialized(), LegacyMcpProbeMessages.list(ID))) {
            var approved = LegacyMcpProbeMessages.canonicalize(JSON.writeValueAsBytes(message));
            assertThat(approved).hasValueSatisfying(body -> assertThat(JSON.readTree(body)).isEqualTo(JSON.valueToTree(message)));
        }
    }

    @Test void rejectsBusinessMethodsAndAdditionalParameters() {
        for (String body : List.of(LIST.replace("tools/list","tools/call"), LIST.replace("tools/list","resources/read"),
                LIST.replace("tools/list","ping"), LIST.replace("}",",\"params\":{}}"),
                LIST.replace("}",",\"attachment\":\"extra\"}"),
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\",\"id\":null}")) rejects(body);
    }

    @Test void rejectsBatchDuplicatesOrTrailingDocumentsRatherThanForwardingAmbiguousBytes() {
        rejects("["+LIST+"]");
        rejects(LIST+"{}");
        rejects(LIST.replace("\"method\":\"tools/list\"","\"method\":\"tools/call\",\"method\":\"tools/list\""));
        String init = JSON.writeValueAsString(LegacyMcpProbeMessages.initialize(ID));
        rejects(init.replace("\"version\":\"1\"","\"version\":\"0\",\"version\":\"1\""));
    }

    @Test void rejectsUnapprovedInitializeVersionsCapabilitiesAndClients() {
        String init = JSON.writeValueAsString(LegacyMcpProbeMessages.initialize(ID));
        rejects(init.replace(LegacyMcpProbeMessages.VERSION,"2025-03-26"));
        rejects(init.replace("\"capabilities\":{}","\"capabilities\":{\"sampling\":{}}"));
        rejects(init.replace("market-publication-probe","other-client"));
        rejects(init.replace("\"version\":\"1\"","\"version\":1"));
    }

    @Test void rejectsUnboundedNonUtf8AndUntrustedCorrelationIds() {
        rejects(" ".repeat(1024)+LIST);
        rejects(LIST.replace("\""+ID+"\"","42"));
        rejects(LIST.replace(ID,"caller-controlled"));
        rejects("");
        rejects("null");
        assertThat(LegacyMcpProbeMessages.canonicalize(null)).isEmpty();
        assertThat(LegacyMcpProbeMessages.canonicalize(LIST.getBytes(StandardCharsets.UTF_16))).isEmpty();
        assertThat(LegacyMcpProbeMessages.canonicalize(new byte[]{(byte)0xff})).isEmpty();
    }

    @Test void canonicalizesPermittedFormattingWithoutRelayingCallerBytes() {
        var ordinary = LIST.getBytes(StandardCharsets.UTF_8);
        var decorated = (" \t\n" + LIST + "\r\n").getBytes(StandardCharsets.UTF_8);
        assertThat(LegacyMcpProbeMessages.canonicalize(decorated)).hasValueSatisfying(
            approved -> assertThat(approved).isEqualTo(LegacyMcpProbeMessages.canonicalize(ordinary).orElseThrow()));
    }

    private static void rejects(String value) {
        assertThat(LegacyMcpProbeMessages.canonicalize(value.getBytes(StandardCharsets.UTF_8))).isEmpty();
    }
}
