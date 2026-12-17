package vip.mate.llm.model;

import lombok.Data;

import java.util.Map;

@Data
public class ProviderConfigRequest {
    /** Optional display name; absent keeps the existing name. */
    private String name;
    private String apiKey;
    private String baseUrl;
    private String protocol;
    private String chatModel;
    private Map<String, Object> generateKwargs;
    private Boolean requireApiKey;
    /**
     * RFC-009 P3.5: provider's position in the multi-model failover chain.
     * {@code 0} = excluded; positive ints define ascending try-order. When
     * {@code null} the field is left untouched on update.
     */
    private Integer fallbackPriority;

    /**
     * Whether the UI shows a "test connection" action for this provider.
     * Custom providers used to be hardcoded to {@code false}, which hid the
     * button entirely; now it is configurable. {@code null} leaves the
     * existing value untouched on update.
     */
    private Boolean supportConnectionCheck;
}
