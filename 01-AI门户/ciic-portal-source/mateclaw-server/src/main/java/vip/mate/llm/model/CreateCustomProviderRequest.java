package vip.mate.llm.model;

import lombok.Data;

import java.util.List;

@Data
public class CreateCustomProviderRequest {
    private String id;
    private String name;
    private String defaultBaseUrl;
    private String apiKeyPrefix;
    private String protocol;
    private String chatModel;
    private Boolean requireApiKey;
    /**
     * Whether the UI shows a "test connection" action. Defaults to {@code true}
     * for OpenAI-compatible providers (testConnection falls back to a chat
     * completion against the first configured model).
     */
    private Boolean supportConnectionCheck;
    private List<ModelInfoDTO> models;
}
