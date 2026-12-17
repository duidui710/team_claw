package vip.mate.wiki.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import vip.mate.exception.MateClawException;
import vip.mate.wiki.model.WikiKnowledgeBaseEntity;
import vip.mate.wiki.model.WikiTransformationEntity;
import vip.mate.wiki.repository.WikiKnowledgeBaseMapper;
import vip.mate.wiki.repository.WikiRawMaterialMapper;
import vip.mate.wiki.repository.WikiPageMapper;
import java.util.Objects;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import vip.mate.wiki.model.WikiRawMaterialEntity;
import vip.mate.wiki.model.WikiPageEntity;

/** Resolve source ownership from persisted records before reading content or queuing work. */
@Service
@RequiredArgsConstructor
public class WikiTransformationAccessService {
    private final WikiKnowledgeBaseMapper kbMapper;
    private final WikiRawMaterialMapper rawMapper;
    private final WikiPageMapper pageMapper;

    public WikiKnowledgeBaseEntity requireKb(Long kbId, Long workspaceId) {
        WikiKnowledgeBaseEntity kb = ownedKb(kbId);
        if (workspaceId == null || !Objects.equals(kb.getWorkspaceId(), workspaceId)) deny();
        return kb;
    }

    public Long requireRaw(Long rawId, Long workspaceId) {
        Long kbId = rawKb(rawId);
        requireKb(kbId, workspaceId);
        return kbId;
    }

    public Long requirePage(Long pageId, Long workspaceId) {
        Long kbId = pageKb(pageId);
        requireKb(kbId, workspaceId);
        return kbId;
    }

    public WikiKnowledgeBaseEntity requireTemplateForRaw(WikiTransformationEntity template, Long rawId) {
        return requireTemplateForKb(template, rawKb(rawId));
    }

    public WikiKnowledgeBaseEntity requireTemplateForPage(WikiTransformationEntity template, Long pageId) {
        return requireTemplateForKb(template, pageKb(pageId));
    }

    private Long rawKb(Long rawId) {
        var raw = rawId == null ? null : rawMapper.selectOne(new LambdaQueryWrapper<WikiRawMaterialEntity>()
                .select(WikiRawMaterialEntity::getId, WikiRawMaterialEntity::getKbId)
                .eq(WikiRawMaterialEntity::getId, rawId).eq(WikiRawMaterialEntity::getDeleted, 0));
        if (raw == null) throw new MateClawException(404, "Raw material not found");
        return raw.getKbId();
    }

    private Long pageKb(Long pageId) {
        var page = pageId == null ? null : pageMapper.selectOne(new LambdaQueryWrapper<WikiPageEntity>()
                .select(WikiPageEntity::getId, WikiPageEntity::getKbId)
                .eq(WikiPageEntity::getId, pageId).eq(WikiPageEntity::getDeleted, 0));
        if (page == null) throw new MateClawException(404, "Page not found");
        return page.getKbId();
    }

    /** Also used in background execution: global templates are shared, KB-pinned templates are not. */
    public WikiKnowledgeBaseEntity requireTemplateForKb(WikiTransformationEntity template, Long kbId) {
        WikiKnowledgeBaseEntity kb = ownedKb(kbId);
        if (template == null
                || (template.getWorkspaceId() != null && !Objects.equals(template.getWorkspaceId(), kb.getWorkspaceId()))
                || (template.getKbId() != null && !Objects.equals(template.getKbId(), kbId))) deny();
        return kb;
    }

    private WikiKnowledgeBaseEntity ownedKb(Long kbId) {
        var kb = kbId == null ? null : kbMapper.selectById(kbId);
        if (kb == null || (kb.getDeleted() != null && kb.getDeleted() != 0))
            throw new MateClawException(404, "Knowledge base not found");
        if (kb.getWorkspaceId() == null || kb.getWorkspaceId() <= 0) deny();
        return kb;
    }

    private static void deny() { throw new MateClawException(403, "Transformation source access denied"); }
}
