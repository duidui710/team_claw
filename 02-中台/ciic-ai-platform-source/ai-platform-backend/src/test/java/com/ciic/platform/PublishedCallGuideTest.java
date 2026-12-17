package com.ciic.platform;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static com.ciic.platform.CapabilityModels.*;
import static org.junit.jupiter.api.Assertions.*;

class PublishedCallGuideTest {
    @Test void legacyModelExampleDoesNotTurnIntoAnAuthorizationScope() {
        var guide = PublishedCallGuide.forInterface(entry("""
                {"protocol":"MODEL","path":"/v1/chat/completions",
                 "probe":{"method":"POST","body":"{\\"model\\":\\"legacy-example\\",\\"note\\":\\"PRIVATE_PROBE_MARKER\\"}"}}
                """));
        var model = guide.parameters().stream().filter(field -> field.name().equals("model")).findFirst().orElseThrow();
        assertTrue(model.required());
        assertFalse(model.fixed());
        assertEquals("legacy-example", guide.request().get("model"));
        assertFalse(encode(guide).contains("PRIVATE_PROBE_MARKER"));
    }

    @Test void scopedAndSchemaConstrainedValuesAreUsedWithoutDisclosingCredentialEnums() {
        var guide = PublishedCallGuide.forInterface(entry("""
                {"protocol":"HTTP","path":"/lookup",
                 "operation":{"method":"POST","jsonField":"action","jsonValue":"lookup"},
                 "requestValidation":{"bodySchema":{"type":"object","required":["amount","apiKey"],
                   "properties":{"amount":{"type":"integer","minimum":2,"maximum":9},
                                 "apiKey":{"type":"string","enum":["credential-placeholder-test"]}}}}}
                """));
        assertEquals(Map.of("action","lookup","amount",2,"apiKey","<填写凭据>"), guide.request());
        assertFalse(encode(guide).contains("credential-placeholder-test"));
        byte[] same = PublishedCallGuide.applyTrialParameters(guide, bytes("{\"amount\":3}"), false);
        assertEquals(Map.of("action","lookup","amount",3), decodeObject(same));
        var mismatch = assertThrows(ApiException.class, () ->
                PublishedCallGuide.applyTrialParameters(guide, bytes("{\"action\":\"other\"}"), false));
        assertEquals("TRIAL_PARAMETER_FIXED", mismatch.code);
    }

    @Test void speechUsesPublishedVoiceAsTrialDefaultAndAllowsAnExplicitChoice() {
        var guide = PublishedCallGuide.forInterface(entry("""
                {"protocol":"OPENAI_SPEECH","path":"/v1/audio/speech",
                 "operation":{"method":"POST","jsonField":"model","jsonValue":"speech-model"},
                 "probe":{"method":"POST","body":"{\\"model\\":\\"speech-model\\",\\"voice\\":\\"nova\\"}"}}
                """));
        assertEquals("nova", guide.request().get("voice"));
        var voice = guide.parameters().stream().filter(field -> field.name().equals("voice")).findFirst().orElseThrow();
        assertNull(voice.defaultValue());
        assertEquals("nova", voice.trialDefault());
        assertEquals("nova", decodeObject(PublishedCallGuide.applyTrialParameters(guide, bytes("{}"), false)).get("voice"));
        assertEquals("cedar", decodeObject(PublishedCallGuide.applyTrialParameters(guide, bytes("{\"voice\":\"cedar\"}"), false)).get("voice"));
    }

    @Test void thinkingControlsFollowThePublishedInterfaceWithoutAddingDefaultValuesToRequests() {
        var guide = PublishedCallGuide.forInterface(entry("""
                {"protocol":"MODEL","path":"/v1/chat/completions",
                 "operation":{"method":"POST","jsonField":"model","jsonValue":"model-a"},
                 "chatThinking":{"toggleField":"chat_template_kwargs.enable_thinking","defaultEnabled":false,
                                 "effortValues":["low","high"],"defaultEffort":"low"}}
                """));
        var toggle = guide.parameters().stream().filter(field -> field.label().equals("思考开关")).findFirst().orElseThrow();
        assertEquals(List.of("chat_template_kwargs", "enable_thinking"), toggle.requestPath());
        assertEquals(false, toggle.defaultValue());
        var effort = guide.parameters().stream().filter(field -> field.name().equals("reasoning_effort")).findFirst().orElseThrow();
        assertEquals("low", effort.defaultValue());
        assertEquals(List.of("low", "high"), effort.constraints().get("enum"));
        assertFalse(guide.request().containsKey("chat_template_kwargs"));
        assertFalse(guide.request().containsKey("reasoning_effort"));
        assertEquals("model-a", guide.request().get("model"));
    }

    @Test void onlyThinkingDeclarationsCanUseTheGuidePublicationPath() {
        String original = """
                {"interfaces":[{"interfaceId":"same","key":"chat","protocol":"MODEL","path":"/v1/chat/completions",
                 "upstreamId":"upstream-a","upstreamPath":"/chat",
                 "operation":{"method":"POST","jsonField":"model","jsonValue":"model-a"}}]}
                """;
        var previous = decode(original);
        var newGuide = decode(original.replace("\"upstreamId\"", """
                "chatThinking":{"toggleField":"enable_thinking","defaultEnabled":true},"upstreamId"
                """.strip()));
        assertTrue(CallGuidePublication.onlyThinkingChanged(previous, newGuide));
        assertFalse(CallGuidePublication.onlyThinkingChanged(previous, previous));
        for (var change : Map.of("model-a","model-b", "upstream-a","upstream-b",
                "/v1/chat/completions","/alt/v1/chat/completions", "\"same\"","\"different\"").entrySet()) {
            assertFalse(CallGuidePublication.onlyThinkingChanged(previous, decode(
                    encode(newGuide).replace(change.getKey(), change.getValue()))));
        }
    }

    @Test void guideReleaseUpdatesTheNativeRevisionMarkerAndKeepsOtherHeaders() {
        String headers = "X-Platform-Revision rev-1\nX-Other value";
        assertEquals("X-Platform-Revision rev-2\nX-Other value",
                CallGuidePublication.revisionHeader(headers, "rev-1", "rev-2"));
        assertEquals("NATIVE_DRIFT", assertThrows(ApiException.class,
                () -> CallGuidePublication.revisionHeader(headers, "unknown", "rev-2")).code);
    }

    private static Interface entry(String json) {
        return decode("{\"interfaces\":["+json+"]}").interfaces().getFirst();
    }
    private static byte[] bytes(String json) { return json.getBytes(StandardCharsets.UTF_8); }
    private static Map<?,?> decodeObject(byte[] body) {
        return tools.jackson.databind.json.JsonMapper.builder().build().readValue(body, Map.class);
    }
}
