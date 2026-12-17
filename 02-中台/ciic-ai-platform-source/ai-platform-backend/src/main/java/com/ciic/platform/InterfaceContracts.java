package com.ciic.platform;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import static com.ciic.platform.CapabilityModels.*;
import static com.ciic.platform.CapturePlans.Protocol;

/** The wire formats of fixed API contracts. The JSON probe and browser input
 * describe parameters, and the platform encodes file parameters for the upstream. */
final class InterfaceContracts {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
    private static final Map<String,String> FILE_EXTENSIONS = Map.ofEntries(
        Map.entry("audio/wav","wav"),Map.entry("audio/x-wav","wav"),Map.entry("audio/mpeg","mp3"),
        Map.entry("audio/mp4","m4a"),Map.entry("audio/webm","webm"),Map.entry("audio/ogg","ogg"),
        Map.entry("audio/flac","flac"),Map.entry("image/png","png"),Map.entry("image/jpeg","jpg"),Map.entry("image/webp","webp"),
        Map.entry("video/mp4","mp4"),Map.entry("video/webm","webm"));
    private InterfaceContracts() {}

    static List<Map<String,Object>> options(boolean protectedLegacyDrafts) {
        // Only a deployment with the protected worker can open this authoring path. An individual
        // revision still needs independent enrollment before it can be published.
        return Arrays.stream(Protocol.values()).filter(p -> protectedLegacyDrafts || p != Protocol.MCP_LEGACY_HTTP_SSE).map(protocol -> {
            var option = new LinkedHashMap<String,Object>();
            option.put("code",protocol.name());
            option.put("label",protocol.label);
            option.put("purpose",protocol.purpose);
            option.put("path",protocol.path);
            option.put("method",protocol.method);
            option.put("selector",protocol.selector);
            option.put("fixed",protocol.fixedContract());
            option.put("aiService",protocol.acceptsAiService());
            if (protocol == Protocol.MODEL) option.put("upstreamModelMapping",true);
            if (protocol.fixedContract()) option.put("sample",sample(protocol));
            return (Map<String,Object>) option;
        }).toList();
    }

    static Map<String,Object> sample(Protocol protocol) {
        return switch (protocol) {
            case OPENAI_RESPONSES, OPENAI_EMBEDDINGS -> Map.of("input","hello");
            case VLLM_RERANK, COHERE_RERANK -> Map.of("query","weather","documents",List.of("today's weather","a book"));
            case OPENAI_SPEECH -> Map.of("input","hello","voice","alloy");
            case OPENAI_IMAGE_GENERATION, OPENAI_IMAGE_EDIT -> Map.of("prompt","A blue circle");
            default -> Map.of();
        };
    }

    static void validate(InterfaceInput input, Probe probe) {
        var protocol=input.protocol();
        if (!protocol.fixedContract()) return;
        if (!input.path().endsWith(protocol.path) || !protocol.method.equals(probe.method()))
            throw invalid("此协议使用 "+protocol.method+" "+protocol.path+"，可在对外路径前设置服务前缀");
        String model=OperationScope.probeValue(probe,"model");
        if (model == null || !model.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}"))
            throw invalid("上线检查须填写调用使用的模型名");
        wire(protocol,probe.body().getBytes(StandardCharsets.UTF_8),model,true);
    }

    record Wire(String contentType, byte[] body) {}

    static Wire responsesChat(byte[] input,String model) {
        var chat=JSON.readTree(TrialModelRequest.body(input,model,true,false));
        var response=JSON.createObjectNode();
        response.put("model",model);
        response.set("input",chat.get("messages"));
        response.put("stream",true);
        return new Wire("application/json",JSON.writeValueAsBytes(response));
    }

    static Wire wire(Protocol protocol, byte[] input, String model, boolean probe) {
        if (!protocol.fixedContract()) return new Wire("application/json",input);
        if (protocol.realtime()) return new Wire("application/json",new byte[0]);
        if (model==null) throw invalid("接口尚未绑定调用模型");
        ObjectNode json;
        try {
            if (!(JSON.readTree(input) instanceof ObjectNode node)) throw invalid("请求参数须为 JSON 对象");
            json=node;
        } catch (tools.jackson.core.JacksonException e) { throw invalid("请求参数须为 JSON 对象"); }
        json.put("model",model);
        switch (protocol) {
            case OPENAI_RESPONSES, OPENAI_EMBEDDINGS -> {
                if (!text(json.get("input")) && !items(json.get("input"))) throw invalid("请填写输入内容");
            }
            case VLLM_RERANK, COHERE_RERANK -> {
                if (!text(json.get("query")) || !items(json.get("documents"))) throw invalid("请填写查询和候选文档");
            }
            case OPENAI_SPEECH -> {
                if (!text(json.get("input")) || !text(json.get("voice"))) throw invalid("请填写文本和音色");
            }
            case OPENAI_IMAGE_GENERATION, OPENAI_IMAGE_EDIT -> {
                if (!text(json.get("prompt"))) throw invalid("请填写图像提示词");
            }
            default -> { }
        }
        return protocol.multipart()?multipart(protocol,json,probe):new Wire("application/json",JSON.writeValueAsBytes(json));
    }

    private static Wire multipart(Protocol protocol, ObjectNode json, boolean probe) {
        boolean image=protocol==Protocol.OPENAI_IMAGE_EDIT;
        String field=image?"image":"file";
        String mime=image?"image/png":"audio/wav";
        byte[] bytes;
        if (probe && !json.has(field)) bytes=image?sampleImage():sampleAudio();
        else {
            JsonNode file=json.get(field);
            if (!text(file==null?null:file.get("base64")) || !text(file.get("mediaType")))
                throw invalid("请选择要提交的文件");
            mime=file.get("mediaType").asText();
            if (!FILE_EXTENSIONS.containsKey(mime) || image!=mime.startsWith("image/"))
                throw invalid("文件类型与此接口规格不匹配");
            try { bytes=Base64.getDecoder().decode(file.get("base64").asText()); }
            catch (IllegalArgumentException e) { throw invalid("文件编码无效"); }
            if (bytes.length==0) throw invalid("上传文件为空");
        }
        String boundary="platform-"+UUID.randomUUID();
        var content=new ByteArrayOutputStream();
        json.properties().forEach(part -> {
            if (field.equals(part.getKey())) return;
            if (!part.getKey().matches("[a-z][a-z0-9_]{0,63}") || !part.getValue().isValueNode() || part.getValue().isNull())
                throw invalid("文件表单参数须使用标准字段名和单一值");
            append(content,"--"+boundary+"\r\nContent-Disposition: form-data; name=\""+part.getKey()+"\"\r\n\r\n");
            append(content,part.getValue().asText()+"\r\n");
        });
        append(content,"--"+boundary+"\r\nContent-Disposition: form-data; name=\""+field+"\"; filename=\"upload."
                +FILE_EXTENSIONS.get(mime)+"\"\r\nContent-Type: "+mime+"\r\n\r\n");
        content.writeBytes(bytes);
        append(content,"\r\n--"+boundary+"--\r\n");
        return new Wire("multipart/form-data; boundary="+boundary,content.toByteArray());
    }

    private static void append(ByteArrayOutputStream target,String value) {
        target.writeBytes(value.getBytes(StandardCharsets.UTF_8));
    }
    private static boolean text(JsonNode value) { return value!=null&&value.isString()&&!value.asText().isBlank(); }
    private static boolean items(JsonNode value) { return value!=null&&value.isArray()&&!value.isEmpty(); }
    private static byte[] sampleAudio() {
        int rate=16000, data=rate/2;
        var wav=ByteBuffer.allocate(44+data).order(ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36+data)
           .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short)1)
           .putShort((short)1).putInt(rate).putInt(rate*2).putShort((short)2).putShort((short)16)
           .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(data);
        return wav.array();
    }
    private static byte[] sampleImage() {
        var bytes=new ByteArrayOutputStream();
        try {
            javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(256,256,java.awt.image.BufferedImage.TYPE_INT_ARGB),"png",bytes);
            return bytes.toByteArray();
        } catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }
}
