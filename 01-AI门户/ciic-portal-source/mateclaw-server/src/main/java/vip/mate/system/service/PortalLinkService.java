package vip.mate.system.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vip.mate.exception.MateClawException;
import vip.mate.system.model.PortalLink;
import java.net.URI;
import java.util.*;

@Service
@RequiredArgsConstructor
public class PortalLinkService {
    private static final String KEY = "portal.headerLinks";
    private static final Set<String> ICONS = Set.of("building", "server", "help", "link", "globe", "book", "sparkles", "grid");
    private final SystemSettingService settings;
    private final ObjectMapper mapper;

    public List<PortalLink> get() {
        String value = settings.getString(KEY, null);
        if (value == null) return List.of(
                new PortalLink("platform", "中台", "building", "智能体创建和管理", "/agents", false, true, true),
                new PortalLink("mass", "MASS", "server", "系统设置", "/settings", false, false, true),
                new PortalLink("help", "使用手册", "help", "查看使用手册", "/help", false, false, true));
        try { return validate(mapper.readValue(value, new TypeReference<List<PortalLink>>() {})); }
        catch (MateClawException ex) { throw ex; }
        catch (Exception ex) { throw new MateClawException(500, "门户快捷链接配置读取失败"); }
    }

    @Transactional
    public List<PortalLink> save(List<PortalLink> links) {
        List<PortalLink> validated = validate(links);
        try {
            String value = mapper.writeValueAsString(validated);
            if (value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 60000)
                throw new MateClawException(400, "链接配置内容过长，请减少链接或缩短悬浮提示");
            settings.saveString(KEY, value, "门户右上角快捷链接");
        }
        catch (com.fasterxml.jackson.core.JsonProcessingException ex) { throw new MateClawException(400, "链接配置无效"); }
        return validated;
    }

    private List<PortalLink> validate(List<PortalLink> links) {
        if (links == null || links.size() > 24) throw new MateClawException(400, "最多配置 24 个链接");
        Set<String> ids = new HashSet<>();
        List<PortalLink> result = new ArrayList<>();
        for (PortalLink link : links) {
            if (link == null || link.id() == null || !link.id().matches("[a-zA-Z0-9_-]{1,64}") || !ids.add(link.id()))
                throw new MateClawException(400, "链接标识无效或重复");
            String name = link.name() == null ? "" : link.name().strip();
            String tooltip = link.tooltip() == null ? "" : link.tooltip().strip();
            String url = link.url() == null ? "" : link.url().strip();
            if (name.isEmpty() || name.length() > 40 || tooltip.length() > 200 || !ICONS.contains(link.icon() == null ? "" : link.icon()) || !safeUrl(url))
                throw new MateClawException(400, "请检查链接名称、图标、悬浮提示和地址");
            result.add(new PortalLink(link.id(), name, link.icon(), tooltip, url, link.newTab(), link.adminOnly(), link.enabled()));
        }
        return result;
    }

    static boolean safeUrl(String url) {
        if (url.isBlank() || url.length() > 2048 || url.matches(".*[\\\\\\p{Cntrl}\\s].*")) return false;
        try {
            URI uri = new URI(url);
            if (url.startsWith("/")) return !url.startsWith("//") && !url.startsWith("/%") && uri.getRawAuthority() == null;
            return ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && uri.getUserInfo() == null;
        } catch (Exception ex) { return false; }
    }
}
