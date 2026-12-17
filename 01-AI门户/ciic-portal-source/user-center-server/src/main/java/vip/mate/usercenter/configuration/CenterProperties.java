package vip.mate.usercenter.configuration;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("user-center")
public record CenterProperties(
        @NotBlank String issuer,
        @NotBlank String encryptionKey,
        @NotBlank String bootstrapAdmin,
        @NotBlank String bootstrapPassword,
        @Valid Feishu feishu,
        @Valid Company company,
        @Valid List<Client> clients) {
    public record Feishu(boolean enabled, String appId, String appSecret, String redirectUri) {}
    public record Company(boolean enabled, String baseUrl, String clientId, String clientSecret,
                          String redirectUri, String identityDomain,
                          @org.springframework.boot.context.properties.bind.DefaultValue("false") boolean allowInsecureUpstream) {}
    public record Client(@NotBlank String id, @NotBlank String secret,
                         List<String> redirectUris, List<String> scopes) {}
}
