package vip.mate.llm.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import vip.mate.llm.anthropic.oauth.ClaudeCodeOAuthService;
import vip.mate.llm.failover.AvailableProviderPool;
import vip.mate.llm.failover.ProviderHealthProperties;
import vip.mate.llm.failover.ProviderHealthTracker;
import vip.mate.llm.failover.ProviderInitProbe;
import vip.mate.llm.model.ModelProviderEntity;
import vip.mate.llm.model.ProviderInfoDTO;
import vip.mate.llm.repository.ModelProviderMapper;
import vip.mate.system.service.SettingCrypto;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * At-rest encryption of the model provider API key. Acceptance spec for
 * "密钥加密落库 + 历史明文兼容":
 * <ul>
 *   <li>ciphertext rows decrypt back to plaintext on read;</li>
 *   <li>legacy plaintext rows keep working AND are migrated to ciphertext;</li>
 *   <li>writes persist the {@code enc:v1:} envelope, never plaintext;</li>
 *   <li>the DTO still masks the real key (not the ciphertext).</li>
 * </ul>
 */
class ModelProviderServiceKeyEncryptionTest {

    static {
        // LambdaUpdateWrapper / LambdaQueryWrapper need the MyBatis-Plus TableInfo
        // cache that Spring normally seeds at startup.
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                ModelProviderEntity.class);
    }

    private static final String PLAINTEXT = "sk-test-1234567890";

    private ModelProviderMapper providerMapper;
    private ModelConfigService modelConfigService;
    private AvailableProviderPool pool;

    private SettingCrypto crypto;
    private ModelProviderService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        providerMapper = mock(ModelProviderMapper.class);
        modelConfigService = mock(ModelConfigService.class);
        ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
        ObjectProvider<ClaudeCodeOAuthService> claudeCodeOAuthProvider = mock(ObjectProvider.class);
        when(claudeCodeOAuthProvider.getIfAvailable()).thenReturn(null);
        pool = new AvailableProviderPool();
        ProviderHealthTracker healthTracker = new ProviderHealthTracker(new ProviderHealthProperties());
        ProviderInitProbe initProbe = mock(ProviderInitProbe.class);
        when(initProbe.hasBeenProbed(any())).thenReturn(true);
        ObjectProvider<ProviderInitProbe> initProbeProvider = mock(ObjectProvider.class);
        when(initProbeProvider.getIfAvailable()).thenReturn(initProbe);

        crypto = new SettingCrypto("test-key");
        service = new ModelProviderService(providerMapper, modelConfigService, eventPublisher,
                claudeCodeOAuthProvider, pool, healthTracker, initProbeProvider, crypto);
    }

    private static ModelProviderEntity cloud(String id, String storedApiKey) {
        ModelProviderEntity p = new ModelProviderEntity();
        p.setProviderId(id);
        p.setName(id);
        p.setIsLocal(false);
        p.setIsCustom(false);
        p.setRequireApiKey(true);
        p.setEnabled(true);
        p.setApiKey(storedApiKey);
        return p;
    }

    @Test
    @DisplayName("read: an encrypted row is decrypted before it leaves the service")
    void readDecryptsAtRestKey() {
        when(providerMapper.selectById("openai")).thenReturn(cloud("openai", crypto.encrypt(PLAINTEXT)));

        ModelProviderEntity provider = service.getProviderConfig("openai");

        assertEquals(PLAINTEXT, provider.getApiKey());
        // Already encrypted → no migration write.
        verify(providerMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("legacy: a plaintext row still reads correctly AND is migrated to ciphertext")
    void legacyPlaintextIsMigratedOnRead() {
        when(providerMapper.selectById("openai")).thenReturn(cloud("openai", PLAINTEXT));

        ModelProviderEntity provider = service.getProviderConfig("openai");
        assertEquals(PLAINTEXT, provider.getApiKey(), "legacy plaintext must read back verbatim");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaUpdateWrapper<ModelProviderEntity>> captor =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(providerMapper).update(isNull(), captor.capture());
        boolean anyEncrypted = captor.getValue().getParamNameValuePairs().values().stream()
                .anyMatch(v -> v instanceof String s && crypto.isEncrypted(s));
        assertTrue(anyEncrypted, "migration must write the encrypted envelope, params: "
                + captor.getValue().getParamNameValuePairs());
    }

    @Test
    @DisplayName("legacy sentinel values are NOT migrated (masked / placeholder keys stay untouched)")
    void sentinelValuesAreNotMigrated() {
        when(providerMapper.selectById("openai")).thenReturn(cloud("openai", "********"));

        service.getProviderConfig("openai");

        verify(providerMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("write: setEnabled persists the key encrypted, not in plaintext")
    void writeEncryptsKey() {
        ModelProviderEntity row = cloud("openai", PLAINTEXT);
        row.setEnabled(false); // enabling is the no-replacement branch
        when(providerMapper.selectById("openai")).thenReturn(row);

        // Snapshot the persisted value at call time — persistProvider restores the
        // plaintext on the in-memory entity afterwards, so a captor reference would
        // read the restored value.
        final String[] persisted = new String[1];
        doAnswer(inv -> {
            persisted[0] = ((ModelProviderEntity) inv.getArgument(0)).getApiKey();
            return 1;
        }).when(providerMapper).updateById(any(ModelProviderEntity.class));

        service.setEnabled("openai", true);

        assertNotNull(persisted[0]);
        assertTrue(crypto.isEncrypted(persisted[0]), "persisted api key must be ciphertext, was: " + persisted[0]);
        assertEquals(PLAINTEXT, crypto.decrypt(persisted[0]), "ciphertext must round-trip to the original key");
        assertNotEquals(PLAINTEXT, persisted[0]);
    }

    @Test
    @DisplayName("DTO: the UI still sees a mask of the real key, never the ciphertext")
    void dtoMasksPlaintextNotCiphertext() {
        when(providerMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(cloud("openai", crypto.encrypt(PLAINTEXT))));
        pool.add("openai");

        List<ProviderInfoDTO> list = service.listProviders();

        assertEquals(1, list.size());
        assertEquals("sk-t********7890", list.get(0).getApiKey());
    }
}
