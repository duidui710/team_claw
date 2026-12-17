package vip.mate.identitysample;

import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@DependsOnDatabaseInitialization
public class SampleUsers {
    private final JdbcTemplate jdbc;
    public SampleUsers(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    public Optional<LocalUser> find(String centerId) {
        return jdbc.query("SELECT * FROM sample_user WHERE center_user_id=?",(r,n)->new LocalUser(r.getString("id"),
                r.getString("center_user_id"),r.getString("role"),r.getBoolean("enabled")),centerId).stream().findFirst();
    }
    @Bean ApplicationRunner bootstrapLocalAccess(SampleProperties properties) {
        return args->{
            if (properties.bootstrapUsers()==null || properties.bootstrapUsers().isBlank()) return;
            for (String item:properties.bootstrapUsers().split(",")) {
                String[] pair=item.trim().split("=",-1);
                if (pair.length!=2 || !java.util.Set.of("USER","ADMIN").contains(pair[1])) {
                    throw new IllegalArgumentException("SAMPLE_ALLOWED_USERS entries must be centerUUID=USER|ADMIN");
                }
                UUID.fromString(pair[0]);
                jdbc.update("INSERT INTO sample_user(id,center_user_id,role) VALUES (?,?,?) ON CONFLICT(center_user_id) DO NOTHING",
                        UUID.randomUUID().toString(),pair[0],pair[1]);
            }
        };
    }
    public record LocalUser(String id,String centerId,String role,boolean enabled) {}
}
