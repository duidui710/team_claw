package vip.mate.system.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vip.mate.exception.MateClawException;
import vip.mate.system.model.PortalTool;
import vip.mate.system.model.PortalToolConfiguration;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class PortalToolService {
    private static final String TOOLS_KEY = "portal.tools.catalog";
    private static final String SELECTION_PREFIX = "portal.tools.selection.";
    private final SystemSettingService settings;
    private final ObjectMapper mapper;

    public PortalToolConfiguration getConfiguration(Long userId) {
        List<PortalTool> tools = getTools();
        String saved = settings.getString(SELECTION_PREFIX + userId, null);
        if (saved == null) {
            return new PortalToolConfiguration(tools, tools.stream().limit(4).map(PortalTool::id).toList());
        }
        try {
            List<String> ids = mapper.readValue(saved, new TypeReference<List<String>>() {});
            Set<String> available = new HashSet<>(tools.stream().map(PortalTool::id).toList());
            return new PortalToolConfiguration(tools, ids.stream().filter(available::contains).distinct().limit(8).toList());
        } catch (Exception ex) {
            throw new MateClawException(500, "个人工具展示配置读取失败");
        }
    }

    public List<PortalTool> getTools() {
        String saved = settings.getString(TOOLS_KEY, null);
        if (saved == null) return defaults();
        try {
            return validateTools(mapper.readValue(saved, new TypeReference<List<PortalTool>>() {}));
        } catch (MateClawException ex) {
            throw new MateClawException(500, "工具目录配置读取失败");
        } catch (Exception ex) {
            throw new MateClawException(500, "工具目录配置读取失败");
        }
    }

    @Transactional
    public List<PortalTool> saveTools(List<PortalTool> tools) {
        List<PortalTool> validated = validateTools(tools);
        try {
            String json = mapper.writeValueAsString(validated);
            if (json.getBytes(StandardCharsets.UTF_8).length > 60000)
                throw new MateClawException(400, "工具目录内容过长");
            settings.saveString(TOOLS_KEY, json, "新对话与全部工具目录");
            return validated;
        } catch (JsonProcessingException ex) {
            throw new MateClawException(400, "工具目录无效");
        }
    }

    @Transactional
    public List<String> saveSelection(Long userId, List<String> ids) {
        if (userId == null || ids == null || ids.size() > 8)
            throw new MateClawException(400, "最多选择 8 个工具");
        Set<String> available = new HashSet<>(getTools().stream().map(PortalTool::id).toList());
        Set<String> unique = new HashSet<>();
        for (String id : ids) {
            if (id == null || !available.contains(id) || !unique.add(id))
                throw new MateClawException(400, "工具选择包含无效或重复项目");
        }
        try {
            settings.saveString(SELECTION_PREFIX + userId, mapper.writeValueAsString(ids), "个人新对话工具展示");
            return List.copyOf(ids);
        } catch (JsonProcessingException ex) {
            throw new MateClawException(400, "工具选择无效");
        }
    }

    private List<PortalTool> validateTools(List<PortalTool> tools) {
        if (tools == null || tools.size() > 50) throw new MateClawException(400, "最多配置 50 个工具");
        Set<String> ids = new HashSet<>();
        List<PortalTool> result = new ArrayList<>();
        for (PortalTool tool : tools) {
            if (tool == null || tool.id() == null || !tool.id().matches("[a-zA-Z0-9_-]{1,64}") || !ids.add(tool.id()))
                throw new MateClawException(400, "工具标识无效或重复");
            String name = tool.name() == null ? "" : tool.name().strip();
            String description = tool.description() == null ? "" : tool.description().strip();
            String prompt = tool.prompt() == null ? "" : tool.prompt().strip();
            String url = tool.url() == null ? "" : tool.url().strip();
            if (name.isEmpty() || name.length() > 40 || description.length() > 160
                    || !("business".equals(tool.category()) || "office".equals(tool.category())))
                throw new MateClawException(400, "请检查工具名称、分类和简介");
            if (url.isEmpty()) {
                if (prompt.isEmpty() || prompt.length() > 2000)
                    throw new MateClawException(400, "请填写不超过 2000 字的提示词");
            } else if (!prompt.isEmpty() || !isWebUrl(url)) {
                throw new MateClawException(400, "网页链接工具只能填写有效的 HTTP 或 HTTPS 地址");
            }
            result.add(new PortalTool(tool.id(), name, description, tool.category(), prompt, url.isEmpty() ? null : url));
        }
        return List.copyOf(result);
    }

    private boolean isWebUrl(String url) {
        if (url.length() > 2048) return false;
        try {
            URI uri = URI.create(url);
            return ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && uri.getRawUserInfo() == null && uri.getPort() <= 65535;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private List<PortalTool> defaults() {
        return List.of(
                new PortalTool("visa", "AI签证", "智能签证申请助手", "business", "请作为签证申请助手，帮我梳理签证材料和申请步骤。"),
                new PortalTool("service", "智能客服", "7x24小时智能客服", "business", "请作为智能客服，帮我解答当前问题。"),
                new PortalTool("policy", "全国政策库助手", "全国政策智能查询", "business", "请帮我查询并梳理相关政策。"),
                new PortalTool("risk", "法规风控智库", "法规风险智能分析", "business", "请帮我分析这项业务可能涉及的法规与合规风险。"),
                new PortalTool("meeting", "会议纪要助手", "自动生成会议纪要", "office", "请根据我提供的内容生成结构清晰的会议纪要。"),
                new PortalTool("translate", "AI翻译助手", "多语言智能翻译", "office", "请帮我准确翻译接下来提供的内容。"),
                new PortalTool("prompt", "prompt生成助手", "智能生成优质 prompt", "office", "请根据我的目标生成一个高质量、可直接使用的提示词。"),
                new PortalTool("document", "文档总结大师", "快速总结长文档", "office", "请总结我接下来提供的文档，提炼重点、结论和待办事项。"),
                new PortalTool("contract", "合同审查助手", "识别合同风险与关键条款", "business", "请作为合同审查助手，帮我检查合同中的关键条款、风险点和需要补充确认的问题。"),
                new PortalTool("compliance", "合规问答助手", "制度条款和合规要求解读", "business", "请作为合规问答助手，帮我根据制度和法规要求分析这个问题。"),
                new PortalTool("policy-apply", "政策申报助手", "梳理申报条件、材料和流程", "business", "请作为政策申报助手，帮我梳理申报条件、所需材料、办理流程和注意事项。"),
                new PortalTool("hr", "人事制度助手", "招聘、离职、考勤与人事流程", "business", "请作为人事制度助手，帮我查询并解释相关人事流程、制度依据和办理步骤。"),
                new PortalTool("resume", "简历筛选助手", "提炼候选人亮点与匹配度", "office", "请作为简历筛选助手，帮我分析候选人经历、岗位匹配度、风险点和面试追问建议。"),
                new PortalTool("writing", "AI写作助手", "公文、通知、方案快速成稿", "office", "请作为写作助手，帮我把下面的信息整理成结构清晰、表达专业的文稿。"),
                new PortalTool("email", "邮件润色助手", "商务邮件起草与语气优化", "office", "请作为商务邮件助手，帮我起草或润色一封表达清晰、语气得体的邮件。"),
                new PortalTool("data", "数据分析助手", "表格数据解读和结论提炼", "office", "请作为数据分析助手，帮我分析数据，提炼关键发现、趋势、异常和建议。"),
                new PortalTool("ppt", "PPT大纲助手", "生成汇报结构和页面大纲", "office", "请作为 PPT 大纲助手，帮我生成一份汇报结构、页面标题和每页要点。"),
                new PortalTool("briefing", "信息简报助手", "把复杂信息整理成简报", "office", "请作为信息简报助手，帮我把材料整理成背景、要点、风险和建议四部分。"),
                new PortalTool("research", "调研分析助手", "行业、市场、竞品初步分析", "business", "请作为调研分析助手，帮我围绕这个主题梳理背景、关键问题、可查证信息和分析框架。"),
                new PortalTool("customer-complaint", "投诉处理助手", "梳理客诉事实和回复口径", "business", "请作为投诉处理助手，帮我梳理事实经过、责任边界、沟通口径和后续处理建议。")
        );
    }
}
