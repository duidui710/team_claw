package vip.mate.usercenter.mdm;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("user-center.mdm")
public record MdmProperties(
        boolean enabled,
        String apiKey,
        boolean requireVersion,
        @DefaultValue("false") boolean requireApiKey) {}
