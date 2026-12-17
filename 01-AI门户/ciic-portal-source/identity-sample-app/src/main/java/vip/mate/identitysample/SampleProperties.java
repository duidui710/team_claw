package vip.mate.identitysample;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("identity-sample")
public record SampleProperties(@NotBlank String issuer,@NotBlank String clientSecret,
        @NotBlank String directorySecret,@NotBlank String encryptionKey,String bootstrapUsers) {}
