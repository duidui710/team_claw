package com.ciic.platform;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class TrialModelRequestTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void chatAddsTheBoundModelAndRequestsStreamingUsage() {
        var input = bytes("""
                {"messages":[{"role":"user","content":"你好"},{"role":"assistant","content":"您好"},{"role":"user","content":"继续"}]}
                """);
        var result = JSON.readTree(TrialModelRequest.body(input, "qwen-local", true));
        assertEquals("qwen-local", result.path("model").asText());
        assertTrue(result.path("stream").asBoolean());
        assertTrue(result.path("stream_options").path("include_usage").asBoolean());
        assertEquals(JSON.readTree(input).path("messages"), result.path("messages"));
        assertEquals(4, result.size());
    }

    @Test
    void rejectsModelOverridesAndMalformedHistory() {
        assertInvalid("INVALID_TRIAL_CHAT", """
                {"model":"second","messages":[{"role":"user","content":"hi"}]}
                """, true);
        assertInvalid("INVALID_TRIAL_CHAT", """
                {"messages":[{"role":"system","content":"hi"}]}
                """, true);
        assertInvalid("INVALID_TRIAL_CHAT", """
                {"messages":[{"role":"user","content":"  "}]}
                """, true);
        assertInvalid("INVALID_TRIAL_MODEL", """
                {"model":"bound","model":"second"}
                """, false);
        assertInvalid("INVALID_TRIAL_MODEL", """
                {"model":"bound"} {"model":"second"}
                """, false);
        assertInvalid("INVALID_TRIAL_MODEL", "{}", false);
        assertInvalid("INVALID_TRIAL_CHAT", "", true);
        byte[] oldContent = bytes("{\"model\":\"bound\",\"stream\":false}");
        assertSame(oldContent, TrialModelRequest.body(oldContent, "bound", false));
    }

    @Test
    void onlyAnEnabledModelAcceptsTheBooleanThinkingSelection() {
        for(boolean enabled:new boolean[]{true,false}){
            byte[] input=bytes("{\"messages\":[{\"role\":\"user\",\"content\":\"你好\"}],\"thinking\":"+enabled+"}");
            var request=JSON.readTree(TrialModelRequest.body(input,"bound",true,true));
            assertEquals(enabled,request.get("enable_thinking").asBoolean());
            assertFalse(request.has("thinking"));
            assertEquals("TRIAL_THINKING_UNAVAILABLE",
                    assertThrows(ApiException.class,()->TrialModelRequest.body(input,"bound",true)).code);
        }
        assertInvalid("INVALID_TRIAL_CHAT","{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}],\"thinking\":\"false\"}",true);
    }

    @Test
    void nativeTrialModelRequiresAnExactMatch() {
        assertEquals("bound", TrialModelRequest.nativeModel(List.of(Map.of("matchType", "EQUAL", "matchValue", "bound"))));
        assertNull(TrialModelRequest.nativeModel(List.of(Map.of("matchType", "PREFIX", "matchValue", "bound"))));
        assertNull(TrialModelRequest.nativeModel(List.of()));
        assertEquals("TRIAL_MODEL_NOT_CONFIGURED",
                assertThrows(ApiException.class, () -> TrialModelRequest.body(bytes("{}"), null, true)).code);
    }

    @Test
    void declaredTemplateThinkingSwitchUsesTheNestedRequestField() {
        var request = JSON.readTree(TrialModelRequest.body(bytes("""
                {"messages":[{"role":"user","content":"Hi"}],"thinking":false}
                """), "bound", true, ChatThinking.NESTED));
        assertTrue(request.path("chat_template_kwargs").path("enable_thinking").isBoolean());
        assertFalse(request.path("chat_template_kwargs").path("enable_thinking").asBoolean());
        assertFalse(request.has("enable_thinking"));
    }

    private static void assertInvalid(String code, String input, boolean chat) {
        assertEquals(code, assertThrows(ApiException.class, () ->
                TrialModelRequest.body(bytes(input), "bound", chat)).code);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
