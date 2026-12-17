package vip.mate.usercenter.application;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.server.authorization.client.JdbcRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.transaction.annotation.Transactional;
import vip.mate.usercenter.configuration.SqlDialect;

/** Disabled clients cannot authenticate or start a new authorization. */
public class ManagedClientRepository implements RegisteredClientRepository {
    private final JdbcRegisteredClientRepository delegate;
    private final JdbcTemplate jdbc;
    private final SqlDialect dialect;
    public ManagedClientRepository(JdbcTemplate jdbc, SqlDialect dialect){this.jdbc=jdbc;this.dialect=dialect;this.delegate=new JdbcRegisteredClientRepository(jdbc);}
    @Override @Transactional public void save(RegisteredClient client){
        delegate.save(client);
        jdbc.update(dialect.mysql() ? "INSERT IGNORE INTO uc_client_lifecycle(registered_client_id) VALUES (?)"
                        : "INSERT INTO uc_client_lifecycle(registered_client_id) VALUES (?) ON CONFLICT DO NOTHING",
                client.getId());
    }
    @Override public RegisteredClient findById(String id){return enabled(id)?delegate.findById(id):null;}
    @Override public RegisteredClient findByClientId(String id){
        var client=delegate.findByClientId(id);return client!=null && enabled(client.getId())?client:null;
    }
    public RegisteredClient includingDisabled(String clientId){return delegate.findByClientId(clientId);}
    private boolean enabled(String id){return Boolean.TRUE.equals(jdbc.query("SELECT enabled FROM uc_client_lifecycle WHERE registered_client_id=?",(row,n)->row.getBoolean(1),id).stream().findFirst().orElse(false));}
}
