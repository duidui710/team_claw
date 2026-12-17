package vip.mate.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

class PolarDbxCompatibilityTest {

    @Test
    void normalizesPolarDbxProductLabels() {
        assertThat(DatabaseBootstrapRunner.normalizeDatabaseLabel("PolarDB-X 2.0"))
                .isEqualTo("PolarDB-X");
        assertThat(DatabaseBootstrapRunner.normalizeDatabaseLabel("POLARDB for MySQL"))
                .isEqualTo("PolarDB-X");
    }

    @Test
    void polarDbxProfileBuildsMySqlCompatibleJdbcUrl() {
        YamlPropertiesFactoryBean loader = new YamlPropertiesFactoryBean();
        loader.setResources(new ClassPathResource("application-polardbx.yml"));
        Properties properties = loader.getObject();

        assertThat(properties).isNotNull();
        MockEnvironment environment = new MockEnvironment()
                .withProperty("DB_HOST", "polardbx.internal")
                .withProperty("DB_PORT", "3306")
                .withProperty("DB_NAME", "mateclaw_test")
                .withProperty("DB_USE_SSL", "true");
        environment.getPropertySources().addLast(
                new org.springframework.core.env.PropertiesPropertySource("polardbx-profile", properties));

        String configuredUrl = properties.getProperty("spring.datasource.url");
        assertThat(environment.resolveRequiredPlaceholders(configuredUrl))
                .startsWith("jdbc:mysql://polardbx.internal:3306/mateclaw_test")
                .contains("useSSL=true");
        assertThat(properties.getProperty("spring.flyway.locations[0]"))
                .isEqualTo("classpath:db/migration/mysql");
        assertThat(properties.getProperty("mybatis-plus.global-config.db-config.db-type"))
                .isEqualTo("mysql");
    }
}
