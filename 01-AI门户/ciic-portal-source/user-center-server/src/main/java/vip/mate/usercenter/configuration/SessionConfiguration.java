package vip.mate.usercenter.configuration;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.support.GenericConversionService;
import org.springframework.core.serializer.support.DeserializingConverter;
import org.springframework.core.serializer.support.SerializingConverter;
import vip.mate.usercenter.authentication.SecretCipher;

@Configuration
public class SessionConfiguration {
    @Bean("springSessionConversionService")
    GenericConversionService sessionConversionService(SecretCipher cipher) {
        var service = new GenericConversionService();
        var write = new SerializingConverter();
        var read = new DeserializingConverter();
        service.addConverter(Object.class, byte[].class,
                object -> cipher.encrypt(write.convert(object), "center-session-attribute"));
        service.addConverter(byte[].class, Object.class,
                bytes -> read.convert(cipher.decrypt(bytes, "center-session-attribute")));
        return service;
    }
}
