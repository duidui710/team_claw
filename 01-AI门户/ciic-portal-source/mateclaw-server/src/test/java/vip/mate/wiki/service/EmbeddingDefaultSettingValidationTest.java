package vip.mate.wiki.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import vip.mate.llm.controller.ModelConfigController;
import vip.mate.llm.embedding.EmbeddingModelFactory;
import vip.mate.llm.model.ModelConfigEntity;
import vip.mate.llm.model.ModelProviderEntity;
import vip.mate.llm.service.*;
import vip.mate.system.model.SystemSettingEntity;
import vip.mate.system.repository.SystemSettingMapper;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class EmbeddingDefaultSettingValidationTest {
    private final ModelConfigService configs = mock(ModelConfigService.class);
    private final ModelProviderService providers = mock(ModelProviderService.class);
    private final EmbeddingModelFactory factory = mock(EmbeddingModelFactory.class);
    private final SystemSettingMapper settings = mock(SystemSettingMapper.class);
    private final GlobalEmbeddingRefreshService refresh = mock(GlobalEmbeddingRefreshService.class);
    private final ModelConfigController controller = new ModelConfigController(configs, mock(ChatModelCatalogService.class),
            providers, mock(ModelDiscoveryService.class), factory, settings, refresh);

    private ModelConfigEntity validModel() {
        var model = new ModelConfigEntity();
        model.setId(42L); model.setModelType("embedding"); model.setEnabled(true); model.setProvider("company");
        when(configs.getModel(42L)).thenReturn(model);
        var provider = new ModelProviderEntity(); provider.setEnabled(true);
        when(providers.getProviderConfig("company")).thenReturn(provider);
        when(providers.isProviderConfigured("company")).thenReturn(true);
        return model;
    }

    @ParameterizedTest
    @ValueSource(strings = {"deleted", "disabled", "chat", "provider-disabled", "key-missing", "build-failed", "invalid-id"})
    void invalidSelectionDoesNotOverwriteDefaultOrTriggerReembedding(String reason) {
        var model = validModel();
        switch (reason) {
            case "deleted" -> when(configs.getModel(42L)).thenReturn(null);
            case "disabled" -> model.setEnabled(false);
            case "chat" -> model.setModelType("chat");
            case "provider-disabled" -> when(providers.getProviderConfig("company")).thenReturn(new ModelProviderEntity());
            case "key-missing" -> when(providers.isProviderConfigured("company")).thenReturn(false);
            case "build-failed" -> when(factory.buildForTest(model)).thenThrow(new IllegalStateException("private details"));
        }
        var response = controller.setDefaultEmbedding(Map.of("modelId", "invalid-id".equals(reason) ? "bad-id" : "42"));
        assertEquals(400, response.getCode());
        assertFalse(response.getMsg().contains("private details"));
        verifyNoInteractions(settings, refresh);
    }

    @Test
    void validSelectionIsStoredAndSchedulesRefresh() {
        var model = validModel();
        assertEquals(200, controller.setDefaultEmbedding(Map.of("modelId", " 42 ")).getCode());
        verify(factory).buildForTest(model);
        verify(settings).insert(argThat((SystemSettingEntity setting) -> "42".equals(setting.getSettingValue())));
        verify(refresh).refreshAllKnowledgeBases();
    }

    @Test
    void clearingDefaultIsExplicitlyAllowedWithoutSelectingAnAlternative() {
        assertEquals(200, controller.setDefaultEmbedding(Map.of("modelId", "")).getCode());
        verify(settings).insert(argThat((SystemSettingEntity setting) -> "".equals(setting.getSettingValue())));
        verifyNoInteractions(configs, providers, factory);
    }
}
