package vip.mate.llm.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import vip.mate.exception.MateClawException;
import vip.mate.llm.event.ModelConfigChangedEvent;
import vip.mate.llm.model.ModelConfigEntity;
import vip.mate.llm.repository.ModelConfigMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ModelConfigServiceRenameTest {
    @Mock ModelConfigMapper mapper;
    @Mock ApplicationEventPublisher publisher;
    @Mock ModelCapabilityService capabilities;
    @InjectMocks ModelConfigService service;

    private ModelConfigEntity model() {
        ModelConfigEntity model = new ModelConfigEntity();
        model.setId(42L);
        model.setProvider("company");
        model.setModelName("deepseek-v4-flash-2");
        model.setName("旧名称");
        model.setBuiltin(true);
        model.setIsDefault(true);
        model.setEnabled(true);
        model.setTemperature(0.7);
        return model;
    }

    @Test void updatesOnlyDisplayNameAndKeepsRoutingAndDefaultSettings() {
        ModelConfigEntity existing = model();
        when(mapper.selectOne(any())).thenReturn(existing);
        service.renameModel("company", "deepseek-v4-flash-2", "  公司 DeepSeek  ");
        ArgumentCaptor<ModelConfigEntity> update = ArgumentCaptor.forClass(ModelConfigEntity.class);
        verify(mapper).updateById(update.capture());
        ModelConfigEntity patch = update.getValue();
        assertEquals(42L, patch.getId());
        assertEquals("公司 DeepSeek", patch.getName());
        assertNull(patch.getProvider());
        assertNull(patch.getModelName());
        assertNull(patch.getBuiltin());
        assertNull(patch.getEnabled());
        assertNull(patch.getIsDefault());
        assertNull(patch.getTemperature());
        assertEquals("deepseek-v4-flash-2", existing.getModelName());
        assertEquals("旧名称", existing.getName());
        verify(publisher).publishEvent(any(ModelConfigChangedEvent.class));
    }

    @Test void rejectsMissingRoutingFieldsBeforeDatabaseAccess() {
        assertEquals(400, assertThrows(MateClawException.class,
                () -> service.renameModel("", "model", "名称")).getCode());
        assertEquals(400, assertThrows(MateClawException.class,
                () -> service.renameModel("company", " ", "名称")).getCode());
        verifyNoInteractions(mapper, publisher);
    }

    @Test void rejectsBlankAndOverlongNames() {
        for (String name : new String[]{null, "", "  ", "x".repeat(129)}) {
            assertEquals(400, assertThrows(MateClawException.class,
                    () -> service.renameModel("company", "model", name)).getCode());
        }
        verifyNoInteractions(mapper, publisher);
    }

    @Test void returnsNotFoundInsteadOfCreatingAnotherModel() {
        when(mapper.selectOne(any())).thenReturn(null);
        assertEquals(404, assertThrows(MateClawException.class,
                () -> service.renameModel("company", "missing", "名称")).getCode());
        verify(mapper, never()).insert(any(ModelConfigEntity.class));
        verify(mapper, never()).updateById(any(ModelConfigEntity.class));
        verifyNoInteractions(publisher);
    }

    @Test void unchangedNameDoesNotWriteOrInvalidateCaches() {
        when(mapper.selectOne(any())).thenReturn(model());
        service.renameModel("company", "deepseek-v4-flash-2", " 旧名称 ");
        verify(mapper, never()).updateById(any(ModelConfigEntity.class));
        verifyNoInteractions(publisher);
    }
}
