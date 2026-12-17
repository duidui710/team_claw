package vip.mate.llm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import vip.mate.llm.model.ChatModelCatalog;
import vip.mate.llm.model.ModelConfigEntity;
import vip.mate.llm.model.ProviderInfoDTO;

class ChatModelCatalogServiceProviderFilterTest {

    @Test
    void catalogOnlyExposesModelsBackedByEnabledConfiguredProviders() {
        var ready = model("ready-provider", "ready-model");
        var disabled = model("disabled-provider", "catalog-only-model");
        var unconfigured = model("unconfigured-provider", "missing-key-model");

        var providerService = mock(ModelProviderService.class);
        var configService = mock(ModelConfigService.class);
        when(configService.listEnabledModels()).thenReturn(List.of(ready, disabled, unconfigured));
        when(configService.getDefaultModel()).thenReturn(ready);
        when(providerService.listProviders()).thenReturn(List.of(
                provider("ready-provider", true, true),
                provider("disabled-provider", false, true),
                provider("unconfigured-provider", true, false)));

        ChatModelCatalog catalog = new ChatModelCatalogService(providerService, configService).get();

        assertThat(catalog.models()).containsExactly(ready);
        assertThat(catalog.providers()).extracting(ChatModelCatalog.Provider::id)
                .containsExactly("ready-provider");
        assertThat(catalog.defaultModel().getModelName()).isEqualTo("ready-model");
    }

    private static ProviderInfoDTO provider(String id, boolean enabled, boolean configured) {
        var dto = new ProviderInfoDTO();
        dto.setId(id);
        dto.setName(id);
        dto.setProtocol("openai-compatible");
        dto.setEnabled(enabled);
        dto.setConfigured(configured);
        return dto;
    }

    private static ModelConfigEntity model(String provider, String modelName) {
        var entity = new ModelConfigEntity();
        entity.setProvider(provider);
        entity.setModelName(modelName);
        entity.setName(modelName);
        entity.setEnabled(true);
        entity.setModelType("chat");
        return entity;
    }
}
