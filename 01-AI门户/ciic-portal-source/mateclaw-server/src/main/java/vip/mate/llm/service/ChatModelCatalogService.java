package vip.mate.llm.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import vip.mate.llm.model.*;
import java.util.*;

@Service
@RequiredArgsConstructor
public class ChatModelCatalogService {
    private final ModelProviderService providerService;
    private final ModelConfigService configService;

    public ChatModelCatalog get() {
        List<ModelConfigEntity> enabledModels = configService.listEnabledModels();
        List<ChatModelCatalog.Provider> providers = new ArrayList<>();
        List<ModelConfigEntity> models = new ArrayList<>();
        for (ProviderInfoDTO provider : providerService.listProviders()) {
            if (!Boolean.TRUE.equals(provider.getEnabled()) || !Boolean.TRUE.equals(provider.getConfigured())) continue;
            var selected = enabledModels.stream().filter(model -> Boolean.TRUE.equals(model.getEnabled())
                    && (model.getModelType() == null || "chat".equals(model.getModelType()))
                    && Objects.equals(model.getProvider(), provider.getId())).toList();
            if (selected.isEmpty()) continue;
            models.addAll(selected);
            providers.add(new ChatModelCatalog.Provider(provider.getId(), provider.getName(), provider.getProtocol(),
                    Boolean.TRUE.equals(provider.getIsCustom()), Boolean.TRUE.equals(provider.getIsLocal()),
                    true, provider.getLiveness() == Liveness.LIVE, true, provider.getLiveness(),
                    provider.getCooldownRemainingMs(), selected.stream().map(model -> new ModelInfoDTO(model.getModelName(), model.getName())).toList()));
        }
        ModelConfigEntity defaultModel = null;
        if (!models.isEmpty()) {
            ModelConfigEntity selected = configService.getDefaultModel();
            defaultModel = models.stream().filter(model -> Objects.equals(model.getProvider(), selected.getProvider())
                    && Objects.equals(model.getModelName(), selected.getModelName())).findFirst().orElse(null);
        }
        return new ChatModelCatalog(providers, models, defaultModel);
    }
}
