package vip.mate.llm.model;

import java.util.List;

/** Explicit whitelist for every account's chat selector. No credentials, URLs or provider kwargs. */
public record ChatModelCatalog(List<Provider> providers, List<ModelConfigEntity> models, ModelConfigEntity defaultModel) {
    public record Provider(String id, String name, String protocol, boolean isCustom, boolean isLocal,
                           boolean configured, boolean available, boolean enabled, Liveness liveness,
                           Long cooldownRemainingMs, List<ModelInfoDTO> models) { }
}
