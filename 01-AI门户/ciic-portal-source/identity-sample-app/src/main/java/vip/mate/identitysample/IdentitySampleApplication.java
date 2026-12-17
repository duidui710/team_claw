package vip.mate.identitysample;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(SampleProperties.class)
public class IdentitySampleApplication {
    public static void main(String[] args) {
        SpringApplication.run(IdentitySampleApplication.class, args);
    }
}
