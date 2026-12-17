package vip.mate.wiki.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.embedding.EmbeddingModel;
import vip.mate.exception.MateClawException;
import vip.mate.llm.embedding.EmbeddingModelFactory;
import vip.mate.llm.model.ModelConfigEntity;
import vip.mate.llm.model.ModelProviderEntity;
import vip.mate.llm.service.ModelConfigService;
import vip.mate.llm.service.ModelProviderService;
import vip.mate.system.model.SystemSettingEntity;
import vip.mate.system.repository.SystemSettingMapper;
import vip.mate.wiki.WikiProperties;
import vip.mate.wiki.repository.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;

class WikiEmbeddingDefaultSelectionTest {
    private final ModelConfigService configs = mock(ModelConfigService.class);
    private final ModelProviderService providers = mock(ModelProviderService.class);
    private final SystemSettingMapper settings = mock(SystemSettingMapper.class);
    private final EmbeddingModelFactory factory = mock(EmbeddingModelFactory.class);
    private final WikiChunkMapper chunks = mock(WikiChunkMapper.class);
    private final WikiPageMapper pages = mock(WikiPageMapper.class);
    private final WikiKnowledgeBaseService kbs = mock(WikiKnowledgeBaseService.class);
    private WikiEmbeddingService service;
    private ModelConfigEntity selected;

    @BeforeEach
    void setup() {
        service = new WikiEmbeddingService(chunks, pages, mock(WikiRawMaterialMapper.class), new WikiProperties(),
                factory, configs, kbs, settings, providers, new WikiEmbeddingInputBuilder());
        selected = new ModelConfigEntity();
        selected.setId(42L); selected.setModelName("company-embedding");
        selected.setProvider("company"); selected.setModelType("embedding"); selected.setEnabled(true);
    }

    private void setting(String value) {
        SystemSettingEntity entity = new SystemSettingEntity();
        entity.setSettingValue(value);
        when(settings.selectOne(any())).thenReturn(entity);
    }

    private void validSelection() {
        setting("42");
        when(configs.getModel(42L)).thenReturn(selected);
        var provider = new ModelProviderEntity(); provider.setEnabled(true);
        when(providers.getProviderConfig("company")).thenReturn(provider);
        when(providers.isProviderConfigured("company")).thenReturn(true);
    }

    private void assertNeverSwitches() {
        verify(configs, never()).findFirstEnabledEmbedding();
        verifyNoInteractions(kbs);
    }

    @Test
    void allKnowledgeBasesUseOnlyTheConfiguredGlobalModel() {
        validSelection();
        EmbeddingModel model = mock(EmbeddingModel.class);
        when(factory.build(selected)).thenReturn(model);
        for (long kbId : new long[]{1L, 2L}) {
            var resolved = service.resolveForKb(kbId);
            assertSame(model, resolved.model());
            assertEquals("company-embedding", resolved.modelName());
        }
        assertTrue(service.isAvailable());
        verify(factory, times(3)).build(selected);
        assertNeverSwitches();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  "})
    void missingDefaultDoesNotSelectAnotherEnabledModel(String value) {
        setting(value);
        assertNull(service.resolveForKb(1L));
        assertFalse(service.isAvailable());
        verifyNoInteractions(configs, factory, providers);
        assertNeverSwitches();
    }

    @Test
    void absentSettingDoesNotSelectAnotherEnabledModel() {
        assertNull(service.resolveForKb(1L));
        assertFalse(service.isAvailable());
        verifyNoInteractions(configs, factory, providers);
        assertNeverSwitches();
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-a-number", "-1", "0", "99999999999999999999999999"})
    void invalidIdIsAnErrorNotAnAbsentConfiguration(String value) {
        setting(value);
        assertEquals(503, assertThrows(MateClawException.class, () -> service.resolveForKb(1L)).getCode());
        assertFalse(service.isAvailable());
        verifyNoInteractions(configs, factory, providers);
        assertNeverSwitches();
    }

    @Test
    void settingsReadFailureNeverTriggersFallback() {
        when(settings.selectOne(any())).thenThrow(new IllegalStateException("database unavailable"));
        assertThrows(MateClawException.class, () -> service.resolveForKb(1L));
        assertFalse(service.isAvailable());
        verifyNoInteractions(configs, factory, providers);
        assertNeverSwitches();
    }

    @ParameterizedTest
    @ValueSource(strings = {"deleted", "disabled", "chat", "provider-disabled", "key-missing", "provider-missing"})
    void invalidDefaultNeverBuildsAnyAlternative(String reason) {
        validSelection();
        switch (reason) {
            case "deleted" -> when(configs.getModel(42L)).thenReturn(null);
            case "disabled" -> selected.setEnabled(false);
            case "chat" -> selected.setModelType("chat");
            case "provider-disabled" -> when(providers.getProviderConfig("company")).thenReturn(new ModelProviderEntity());
            case "key-missing" -> when(providers.isProviderConfigured("company")).thenReturn(false);
            case "provider-missing" -> when(providers.getProviderConfig("company")).thenReturn(null);
        }
        assertThrows(MateClawException.class, () -> service.resolveForKb(1L));
        assertFalse(service.isAvailable());
        verifyNoInteractions(factory);
        assertNeverSwitches();
    }

    @Test
    void initializationFailureCannotBuildAnotherModelOrWriteVectors() {
        validSelection();
        when(factory.build(selected)).thenThrow(new IllegalStateException("private backend detail"));
        var error = assertThrows(MateClawException.class, () -> service.embedMissingChunks(1L));
        assertTrue(error.getMessage().contains("不会自动改用其他模型"));
        assertFalse(error.getMessage().contains("private backend detail"));
        assertFalse(service.isAvailable());
        verify(factory, times(2)).build(selected);
        verifyNoInteractions(chunks, pages);
        assertNeverSwitches();
    }
}
