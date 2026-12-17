package com.ciic.platform;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** Parameter support declared for a particular published chat interface. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ChatThinking(String toggleField, Boolean defaultEnabled, List<String> effortValues, String defaultEffort) {
    static final String TOP_LEVEL = "enable_thinking";
    static final String NESTED = "chat_template_kwargs.enable_thinking";
    static final String UNAVAILABLE = "UNAVAILABLE";

    void validate(CapturePlans.Protocol protocol, CapabilityModels.RequestValidation validation) {
        if (protocol != CapturePlans.Protocol.MODEL)
            throw CapabilityModels.invalid("思考参数适用于 Chat Completions 接口");
        if (toggleField != null && !List.of(TOP_LEVEL, NESTED, UNAVAILABLE).contains(toggleField))
            throw CapabilityModels.invalid("请选择此接口的思考开关字段");
        if (defaultEnabled != null && !hasToggle())
            throw CapabilityModels.invalid("设置思考默认值前，须选择思考开关字段");
        if (effortValues != null && (effortValues.size() > 12 || new HashSet<>(effortValues).size() != effortValues.size()
                || effortValues.stream().anyMatch(value -> value == null || !value.matches("[A-Za-z][A-Za-z0-9_-]{0,23}"))))
            throw CapabilityModels.invalid("思考强度最多填写 12 个不同的有效取值");
        if (defaultEffort != null && (effortValues == null || !effortValues.contains(defaultEffort)))
            throw CapabilityModels.invalid("思考强度默认值须为已声明的一个档位");
        if (validation == null || validation.bodySchema() == null) return;
        if (hasToggle()) checkSchema(validation.bodySchema(), toggleField, "boolean", List.of(true, false));
        if (effortValues != null && !effortValues.isEmpty())
            checkSchema(validation.bodySchema(), "reasoning_effort", "string", effortValues);
    }

    boolean hasToggle() {
        return TOP_LEVEL.equals(toggleField) || NESTED.equals(toggleField);
    }

    private static void checkSchema(Map<?,?> schema, String field, String type, List<?> options) {
        var conflict = CapabilityModels.invalid("思考参数 " + field + " 与请求格式校验冲突");
        for (String key : field.split("\\.")) {
            if (!"object".equals(schema.get("type"))) throw conflict;
            var properties = schema.get("properties") instanceof Map<?,?> map ? map : Map.of();
            if (properties.get(key) instanceof Map<?,?> property) {
                schema = property;
            } else {
                if (Boolean.FALSE.equals(schema.get("additionalProperties"))) throw conflict;
                return;
            }
        }
        if (!type.equals(schema.get("type"))) throw conflict;
        if (schema.get("enum") instanceof List<?> allowed && !allowed.containsAll(options)) throw conflict;
        if (type.equals("string")) {
            int min = schema.get("minLength") instanceof Number n ? n.intValue() : 0;
            int max = schema.get("maxLength") instanceof Number n ? n.intValue() : Integer.MAX_VALUE;
            if (options.stream().anyMatch(value -> value.toString().length() < min || value.toString().length() > max))
                throw conflict;
        }
    }
}
