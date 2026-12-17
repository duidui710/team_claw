package vip.mate.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.repository.UserMapper;
import vip.mate.auth.service.PasswordPolicy;

import java.util.Arrays;
import java.util.Set;

/** Replaces the seed admin password once on server deployments. */
@Slf4j
@Component
@Order(10)
@RequiredArgsConstructor
public class AdminCredentialInitializer implements ApplicationRunner {

    private static final String DEFAULT_PASSWORD = "admin123";
    private static final Set<String> SERVER_PROFILES = Set.of("postgres", "mysql", "kingbase", "polardbx");

    private final Environment environment;
    private final UserMapper userMapper;
    private final BCryptPasswordEncoder passwordEncoder;
    private final PasswordPolicy passwordPolicy;

    @Value("${mateclaw.bootstrap.admin-password:}")
    private String bootstrapPassword;

    @Override
    public void run(ApplicationArguments args) {
        if (Arrays.stream(environment.getActiveProfiles()).noneMatch(SERVER_PROFILES::contains)) return;
        UserEntity admin = userMapper.selectOne(new LambdaQueryWrapper<UserEntity>()
                .eq(UserEntity::getUsername, "admin"));
        if (admin == null || admin.getPassword() == null
                || !passwordEncoder.matches(DEFAULT_PASSWORD, admin.getPassword())) return;

        if (!passwordPolicy.isValid(bootstrapPassword) || DEFAULT_PASSWORD.equals(bootstrapPassword)) {
            throw new IllegalStateException("The seed admin account still uses its default password. "
                    + "Set MATECLAW_ADMIN_PASSWORD to a strong password before starting the server.");
        }
        admin.setPassword(passwordEncoder.encode(bootstrapPassword));
        userMapper.updateById(admin);
        log.info("[Security] Replaced the seed administrator password from MATECLAW_ADMIN_PASSWORD.");
    }
}
