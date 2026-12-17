package com.ciic.platform;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.*;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import static com.ciic.platform.CapabilityModels.*;
import static com.ciic.platform.CapturePlans.Protocol;

/** Consumer-facing projection of an immutable published interface. */
final class PublishedCallGuide {
    private static final Set<String> LIMITS = Set.of("minimum", "maximum", "minLength", "maxLength", "minItems", "maxItems");
    private static final String MCP_VERSION = "2025-03-26";
    private static final JsonMapper JSON = JsonMapper.builder().enable(
            DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Parameter(String name, String label, String location, String type, boolean required,
                     Object defaultValue, boolean fixed, Object fixedValue, Map<String,Object> constraints, String trialControl,
                     Object trialDefault, List<String> requestPath) {}

    record Guide(String method, String transport, String model, List<Parameter> parameters,
                 Map<String,Object> request, Map<String,String> headers, boolean fieldsDeclared,
                 @JsonInclude(JsonInclude.Include.NON_NULL) ChatThinking chatThinking) {}

    private PublishedCallGuide() {}

    static Guide forInterface(Interface iface) {
        var protocol = iface.protocol();
        var scope = iface.operation();
        String method = scope != null ? scope.method() : protocol.method != null ? protocol.method
                : iface.probe() == null ? null : iface.probe().method();
        String name = protocol.selectsModel() ? TrialModelRequest.publishedModel(iface) : null;
        var guide = new Builder(protocol, method, safeValue(name) ? name : null);
        guide.addProtocolFields(protocol == Protocol.OPENAI_SPEECH ? trialVoice(iface) : null);
        guide.addChatThinking(iface.chatThinking());
        if (iface.requestValidation() != null) {
            guide.addSchema(iface.requestValidation().bodySchema(), "BODY");
            guide.addSchema(iface.requestValidation().headerSchema(), "HEADER");
        }
        if (scope != null && scope.hasSelector()) {
            String location = "QUERY".equals(scope.source()) ? "QUERY" : "BODY";
            guide.bind(scope.jsonField(), location, scope.jsonValue());
        } else if (iface.aiRouting() != null && guide.model != null) {
            guide.bind("model", "BODY", guide.model);
        }
        return guide.result();
    }

    static Guide forNative(Protocol protocol, List<String> methods, String model) {
        String method = methods.isEmpty() ? protocol.method : methods.getFirst();
        var guide = new Builder(protocol, method, safeValue(model) ? model : null);
        guide.addProtocolFields(null);
        if (protocol.selectsModel() && guide.model != null) guide.bind("model", "BODY", guide.model);
        return guide.result();
    }

    static String trialVoice(Interface iface) {
        String voice = OperationScope.probeValue(iface.probe(), "voice");
        return voice != null && voice.matches("[A-Za-z0-9._-]{1,64}") && !looksLikeCredential(voice) ? voice : "alloy";
    }

    static byte[] applyTrialParameters(Guide guide, byte[] body, boolean generated) {
        var inputs = guide.parameters().stream().filter(field -> "BODY".equals(field.location())
                && (field.fixedValue() != null || "voice".equals(field.name()) && field.trialDefault() != null)).toList();
        if (inputs.isEmpty()) return body;
        try {
            if (!(JSON.readTree(body) instanceof ObjectNode request)) throw invalid("试用请求须为 JSON 对象");
            for (var field : inputs) {
                if (field.fixedValue() != null) {
                    var value = JSON.valueToTree(field.fixedValue());
                    var requested = request.get(field.name());
                    if (!generated && requested != null && !requested.equals(value))
                        throw new ApiException(422, "TRIAL_PARAMETER_FIXED", "试用参数 "+field.name()+" 已由发布版本固定");
                    request.set(field.name(), value);
                } else if (!request.has(field.name())) request.set(field.name(), JSON.valueToTree(field.trialDefault()));
            }
            return JSON.writeValueAsBytes(request);
        } catch (tools.jackson.core.JacksonException e) {
            throw invalid("试用请求须为有效 JSON 对象");
        }
    }

    private static final class Builder {
        final Protocol protocol;
        final String method;
        final String model;
        final Map<String,Parameter> fields = new LinkedHashMap<>();
        final Map<String,Object> examples = new LinkedHashMap<>();
        final Map<String,String> headers = new LinkedHashMap<>();
        final int[] exampleBudget = {160};
        ChatThinking thinking;

        Builder(Protocol protocol, String method, String model) {
            this.protocol = protocol;
            this.method = method;
            this.model = model;
        }

        void addProtocolFields(String voice) {
            if (protocol.selectsModel()) {
                String location = protocol.realtime() ? "QUERY" : "BODY";
                add("model", "调用模型", location, "string", true, null, null, null, null);
                if (!protocol.realtime()) examples.put("model", model == null ? "<模型名>" : model);
            }
            switch (protocol) {
                case MODEL -> {
                    body("messages", "对话消息", "array", "prompt",
                            List.of(Map.of("role", "user", "content", "请用一句话介绍向量检索。")));
                    stream();
                }
                case OPENAI_RESPONSES -> {
                    body("input", "输入文本或消息列表", "string | array", "prompt", "请用一句话介绍向量检索。");
                    stream();
                }
                case OPENAI_EMBEDDINGS -> body("input", "待向量化文本", "string | array", "text", "向量检索");
                case VLLM_RERANK, COHERE_RERANK -> {
                    body("query", "查询", "string", "text", "如何做语义检索");
                    body("documents", "候选文档", "array", "lines", List.of("用向量检索相似内容", "为图片添加水印"));
                }
                case OPENAI_TRANSCRIPTIONS -> body("file", "音频文件", "file", "audio", "sample.wav");
                case OPENAI_SPEECH -> {
                    body("input", "待朗读文本", "string", "text", "你好，欢迎使用语音服务。");
                    add("voice", "音色", "BODY", "string", true, null, null, "text", voice);
                    examples.put("voice", voice);
                }
                case OPENAI_IMAGE_GENERATION, OPENAI_IMAGE_EDIT -> {
                    body("prompt", "图像提示词", "string", "text", "在白色背景上画一个蓝色圆形");
                    if (protocol == Protocol.OPENAI_IMAGE_EDIT) body("image", "原图", "file", "image", "sample.png");
                }
                case OPENAI_REALTIME -> add("item.content[].text", "实时输入文本", "EVENT", "string", true, null, null, "prompt", null);
                case MCP_STREAMABLE_HTTP -> {
                    headers.put("Accept", "application/json, text/event-stream");
                    add("jsonrpc", "消息协议版本", "BODY", "string", true, null, "2.0", null, null);
                    add("method", "调用操作", "BODY", "string", true, null, null, null, null);
                    add("id", "请求标识", "BODY", "integer | string", true, null, null, null, null);
                    add("params", "操作参数", "BODY", "object", false, null, null, null, null);
                    examples.putAll(Map.of("jsonrpc", "2.0", "id", 1, "method", "initialize", "params",
                            Map.of("protocolVersion", MCP_VERSION, "capabilities", Map.of(), "clientInfo",
                                    Map.of("name", "market-example", "version", "1.0"))));
                }
                default -> { }
            }
        }

        void body(String name, String label, String type, String control, Object example) {
            add(name, label, "BODY", type, true, null, null, control, null);
            examples.put(name, example);
        }

        void stream() {
            add("stream", "流式响应", "BODY", "boolean", false, false, null, null, true);
            examples.put("stream", false);
        }

        void add(String name, String label, String location, String type, boolean required,
                 Object fallback, Object fixed, String control, Object trialDefault) {
            fields.put(location + ":" + name,
                    new Parameter(name, label, location, type, required, fallback, fixed != null, fixed, Map.of(), control, trialDefault, null));
        }

        void addChatThinking(ChatThinking declared) {
            thinking = declared;
            if (declared == null) return;
            if (declared.hasToggle()) {
                var path = ChatThinking.NESTED.equals(declared.toggleField())
                        ? List.of("chat_template_kwargs", "enable_thinking") : null;
                fields.put("BODY:" + declared.toggleField(), new Parameter(declared.toggleField(), "思考开关",
                        "BODY", "boolean", false, declared.defaultEnabled(), false, null, Map.of(), null, null, path));
            }
            if (declared.effortValues() != null && !declared.effortValues().isEmpty()) {
                fields.put("BODY:reasoning_effort", new Parameter("reasoning_effort", "思考强度", "BODY", "string",
                        false, declared.defaultEffort(), false, null, Map.of("enum", declared.effortValues()), null, null, null));
            }
        }

        void addSchema(Map<String,Object> schema, String location) {
            if (schema == null) return;
            Set<?> required = schema.get("required") instanceof List<?> list ? new HashSet<>(list) : Set.of();
            Map<?,?> properties = schema.get("properties") instanceof Map<?,?> map ? map : Map.of();
            var names = new LinkedHashSet<Object>(properties.keySet());
            names.addAll(required);
            for (Object key : names) {
                if (!(key instanceof String name) || name.codePoints().anyMatch(Character::isISOControl)) continue;
                if (location.equals("HEADER") && Set.of("authorization","cookie","content-type","accept").contains(name)) continue;
                var definition = properties.get(name) instanceof Map<?,?> map ? map : Map.of();
                String index = location + ":" + name;
                var base = fields.get(index);
                String type = Objects.toString(definition.get("type"), base == null ? "任意类型" : base.type());
                var constraints = new TreeMap<String,Object>(base == null ? Map.of() : base.constraints());
                LIMITS.forEach(limit -> {
                    if (definition.get(limit) instanceof Number n) constraints.put(limit, n);
                });
                List<?> choices = definition.get("enum") instanceof List<?> list ? list : List.of();
                var safeChoices = sensitiveField(name) ? List.of() : choices.stream().filter(PublishedCallGuide::safeValue).toList();
                if (choices.size() == safeChoices.size() && !safeChoices.isEmpty()) constraints.putIfAbsent("enum", safeChoices);
                boolean fixed = choices.size() == 1 || base != null && base.fixed();
                Object value = choices.size() == 1 && safeChoices.size() == 1 ? safeChoices.getFirst()
                        : base == null ? null : base.fixedValue();
                boolean mustSend = required.contains(name) || base != null && base.required();
                fields.put(index, new Parameter(name, base == null ? name : base.label(), location,
                        type, mustSend, !fixed && base != null ? base.defaultValue() : null, fixed, value,
                        constraints, base == null ? null : base.trialControl(), base == null ? null : base.trialDefault(),
                        base == null ? null : base.requestPath()));
                if (mustSend || examples.containsKey(name) && location.equals("BODY")) {
                    Object example = location.equals("BODY") ? examples.get(name) : null;
                    Object sample = value != null ? value
                            : example != null && !sensitiveField(name)
                              && (safeChoices.isEmpty() || safeChoices.contains(example)) ? example
                            : !safeChoices.isEmpty() ? safeChoices.getFirst() : schemaExample(definition, name, 0, exampleBudget);
                    if (location.equals("HEADER")) headers.put(name, Objects.toString(sample));
                    else examples.put(name, sample);
                }
            }
        }

        void bind(String name, String location, String value) {
            var base = fields.get(location + ":" + name);
            Object safe = sensitiveField(name) || looksLikeCredential(value) ? null : value;
            fields.put(location + ":" + name, new Parameter(name, base == null ? name : base.label(),
                    location, "string", true, null, true, safe, base == null ? Map.of() : base.constraints(),
                    null, null, null));
            if (location.equals("BODY")) examples.put(name, safe == null ? "<填写接口指定值>" : safe);
        }

        Guide result() {
            String transport = protocol.realtime() ? "WEBSOCKET"
                    : protocol.multipart() ? "MULTIPART" : protocol == Protocol.MCP_STREAMABLE_HTTP ? "MCP" : "JSON";
            return new Guide(protocol == Protocol.MCP_STREAMABLE_HTTP ? "POST" : method, transport, model,
                    List.copyOf(fields.values()), Collections.unmodifiableMap(examples),
                    Collections.unmodifiableMap(headers), !fields.isEmpty(), thinking);
        }
    }

    private static boolean sensitiveField(String name) {
        String normalized = name.toLowerCase(Locale.ROOT).replaceAll("[_\\-.]", "");
        return normalized.contains("password") || normalized.contains("secret") || normalized.endsWith("token")
                || normalized.contains("apikey") || normalized.contains("authorization") || normalized.contains("cookie");
    }

    private static boolean looksLikeCredential(String value) {
        return value.matches("(?i)bearer\\s+.*|(?:sk|ak)-[a-z0-9_-]{12,}");
    }

    private static boolean safeValue(Object value) {
        return value instanceof Boolean || value instanceof Number
                || value instanceof String text && text.length() <= 128
                && text.codePoints().noneMatch(Character::isISOControl) && !looksLikeCredential(text);
    }

    private static Object schemaExample(Map<?,?> schema, String name, int depth, int[] budget) {
        if (sensitiveField(name)) return "<填写凭据>";
        if (depth > 8 || --budget[0] < 0) return null;
        if (schema.get("enum") instanceof List<?> values) {
            for (Object value : values) if (safeValue(value)) return value;
        }
        return switch (Objects.toString(schema.get("type"), "")) {
            case "integer", "number" -> schema.get("minimum") instanceof Number number ? number
                    : schema.get("maximum") instanceof Number number && number.doubleValue() < 0 ? number : 0;
            case "boolean" -> false;
            case "array" -> {
                var item = schema.get("items") instanceof Map<?,?> map ? map : Map.of();
                int minimum = schema.get("minItems") instanceof Number number ? Math.min(number.intValue(), 8) : 0;
                var values = new ArrayList<>();
                for (int i=0; i<minimum && budget[0]>0; i++) values.add(schemaExample(item, name, depth+1, budget));
                yield values;
            }
            case "object" -> {
                Map<?,?> properties = schema.get("properties") instanceof Map<?,?> map ? map : Map.of();
                var result = new LinkedHashMap<String,Object>();
                if (schema.get("required") instanceof List<?> required) for (var key : required)
                    if (key instanceof String field && field.codePoints().noneMatch(Character::isISOControl))
                        result.put(field, schemaExample(properties.get(key) instanceof Map<?,?> map ? map : Map.of(),
                                field, depth+1, budget));
                yield result;
            }
            case "null" -> null;
            default -> {
                int min = schema.get("minLength") instanceof Number number ? number.intValue() : 1;
                int max = schema.get("maxLength") instanceof Number number ? number.intValue() : 16;
                yield "x".repeat(Math.min(128, Math.min(max, Math.max(1, min))));
            }
        };
    }
}
