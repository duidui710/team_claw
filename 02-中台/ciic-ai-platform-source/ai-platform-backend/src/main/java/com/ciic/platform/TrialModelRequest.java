package com.ciic.platform;

import java.util.List;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Builds the text chat request from the model bound to the trial permission. */
final class TrialModelRequest {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private TrialModelRequest() {}

    static String publishedModel(CapabilityModels.Interface entry) {
        if (entry.protocol().selectsModel() && entry.operation()!=null) return modelName(entry.operation().jsonValue());
        if (entry.aiRouting() != null) return modelName(entry.aiRouting().logicalModel());
        var probe = entry.probe();
        if (probe == null || probe.body() == null) return null;
        try {
            var root = JSON.readTree(probe.body());
            var model = root == null ? null : root.get("model");
            return model != null && model.isString() ? modelName(model.asText()) : null;
        } catch (JacksonException e) {
            return null;
        }
    }

    static String nativeModel(Object predicates) {
        if (!(predicates instanceof List<?> list) || list.size() != 1) return null;
        var predicate = GatewayInventory.map(list.getFirst());
        return "EQUAL".equals(predicate.get("matchType")) ? modelName(predicate.get("matchValue")) : null;
    }

    private static String modelName(Object value) {
        return value instanceof String name && !name.isBlank() && name.length() <= 128
                && name.codePoints().noneMatch(Character::isISOControl) ? name : null;
    }

    static byte[] body(byte[] input, String model, boolean chat) {
        return body(input,model,chat,false);
    }

    static byte[] body(byte[] input, String model, boolean chat, boolean thinkingSupported) {
        return body(input, model, chat, thinkingSupported ? ChatThinking.TOP_LEVEL : null);
    }

    static byte[] body(byte[] input, String model, boolean chat, String thinkingField) {
        if (model == null) throw new ApiException(409, "TRIAL_MODEL_NOT_CONFIGURED", "请能力提供者为此接口设置一个试用模型。");
        JsonNode payload;
        try {
            payload = JSON.readTree(input);
        } catch (JacksonException e) {
            throw invalidModel(chat);
        }
        if (payload == null || !payload.isObject()) throw invalidModel(chat);
        if (!chat) {
            if (!payload.path("model").isString() || !model.equals(payload.path("model").asText()))
                throw invalidModel(false);
            return input;
        }

        var messages = payload.path("messages");
        var thinking=payload.get("thinking");
        if (payload.size() != (thinking==null?1:2) || (thinking!=null&&!thinking.isBoolean())
                || !messages.isArray() || messages.size() % 2 != 1)
            throw invalidModel(true);
        if(thinking!=null&&thinkingField==null)
            throw new ApiException(422,"TRIAL_THINKING_UNAVAILABLE","当前模型未开放思考模式选择。");
        for (int i = 0; i < messages.size(); i++) {
            var message = messages.get(i);
            var role = i % 2 == 0 ? "user" : "assistant";
            var content = message.path("content");
            if (!message.isObject() || message.size() != 2 || !role.equals(message.path("role").asText())
                    || !content.isString() || content.asText().isBlank())
                throw invalidModel(true);
        }
        var request=new java.util.LinkedHashMap<String,Object>(Map.of("model", model, "messages", messages,
                "stream", true,"stream_options", Map.of("include_usage", true)));
        if (thinking != null) {
            if (ChatThinking.NESTED.equals(thinkingField)) {
                request.put("chat_template_kwargs", Map.of(ChatThinking.TOP_LEVEL, thinking.asBoolean()));
            } else {
                request.put(ChatThinking.TOP_LEVEL, thinking.asBoolean());
            }
        }
        return JSON.writeValueAsBytes(request);
    }

    private static ApiException invalidModel(boolean chat) {
        return chat
                ? new ApiException(422, "INVALID_TRIAL_CHAT", "试用请求须包含有效的文字对话。")
                : new ApiException(422, "INVALID_TRIAL_MODEL", "试用只能调用该接口绑定的模型。");
    }
}
