package vip.mate.llm.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import vip.mate.llm.model.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChatModelCatalogServiceTest {
    private final ModelProviderService providers = mock(ModelProviderService.class);
    private final ModelConfigService models = mock(ModelConfigService.class);
    private final ChatModelCatalogService service = new ChatModelCatalogService(providers, models);

    @Test void returnsOnlyGloballyEnabledConfiguredChatModelsWithSavedNames() {
        var active = provider("company", true, true);
        var missing = provider("unconfigured", true, false);
        var disabled = provider("disabled", false, true);
        var selected = model("company", "chat-api-id", "管理员命名", true, "chat");
        when(providers.listProviders()).thenReturn(List.of(active, missing, disabled));
        when(models.listEnabledModels()).thenReturn(List.of(selected,
                model("company", "off", "停用", false, "chat"),
                model("company", "embedding", "向量", true, "embedding"),
                model("unconfigured", "qwen", "未配置", true, "chat"),
                model("disabled", "gpt", "提供商停用", true, "chat")));
        when(models.getDefaultModel()).thenReturn(selected);
        var catalog = service.get();
        assertEquals(1, catalog.providers().size());
        assertEquals("公司统一模型", catalog.providers().getFirst().name());
        assertEquals("管理员命名", catalog.providers().getFirst().models().getFirst().getName());
        assertEquals(List.of(selected), catalog.models());
        assertSame(selected, catalog.defaultModel());
    }
    @Test void serializesAnExplicitWhitelistWithoutProviderSecretsOrEndpoints() throws Exception {
        var provider = provider("company", true, true);
        provider.setApiKey("secret-key"); provider.setBaseUrl("http://secret.internal");
        provider.setGenerateKwargs(java.util.Map.of("token", "private-token"));
        var selected = model("company", "chat", "对话", true, null);
        when(providers.listProviders()).thenReturn(List.of(provider));
        when(models.listEnabledModels()).thenReturn(List.of(selected));
        when(models.getDefaultModel()).thenReturn(selected);
        var json = new ObjectMapper().writeValueAsString(service.get());
        for (var forbidden : List.of("apiKey", "baseUrl", "generateKwargs", "secret-key", "secret.internal", "private-token"))
            assertFalse(json.contains(forbidden), forbidden);
    }
    @Test void preservesCooldownWithoutPretendingThatTheProviderIsLive() {
        var provider = provider("company", true, true); provider.setLiveness(Liveness.COOLDOWN);
        var selected = model("company", "chat", "对话", true, "chat");
        when(providers.listProviders()).thenReturn(List.of(provider));
        when(models.listEnabledModels()).thenReturn(List.of(selected));
        when(models.getDefaultModel()).thenReturn(selected);
        var catalog = service.get();
        assertEquals(Liveness.COOLDOWN, catalog.providers().getFirst().liveness());
        assertFalse(catalog.providers().getFirst().available());
        assertSame(selected, catalog.defaultModel());
    }
    @Test void anEmptyConfiguredCatalogDoesNotExposeUnconfiguredSeedModels() {
        when(providers.listProviders()).thenReturn(List.of(provider("seed", true, false)));
        when(models.listEnabledModels()).thenReturn(List.of(model("seed", "demo", "Demo", true, "chat")));
        var catalog = service.get();
        assertTrue(catalog.providers().isEmpty()); assertTrue(catalog.models().isEmpty()); assertNull(catalog.defaultModel());
        verify(models, never()).getDefaultModel();
    }
    private ProviderInfoDTO provider(String id, boolean enabled, boolean configured) {
        var provider = new ProviderInfoDTO(); provider.setId(id); provider.setName("公司统一模型");
        provider.setEnabled(enabled); provider.setConfigured(configured); provider.setLiveness(Liveness.LIVE);
        return provider;
    }
    private ModelConfigEntity model(String provider, String id, String name, boolean enabled, String type) {
        var model = new ModelConfigEntity(); model.setProvider(provider); model.setModelName(id);
        model.setName(name); model.setEnabled(enabled); model.setModelType(type); return model;
    }
}
