package vip.mate.usercenter.application;

import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import vip.mate.usercenter.change.ChangeLog;
import vip.mate.usercenter.configuration.SqlDialect;
import vip.mate.usercenter.identity.IdentityService;

@Service
public class DirectoryAccess {
    public static final Set<String> USER_FIELDS = Set.of("id", "sourceSystem", "personCode", "loginName", "displayName", "email",
            "category", "active", "deleted", "effective", "stateVersion", "credentialEpoch", "companyCode", "departmentCode", "organizationPending");
    private final JdbcTemplate jdbc;
    private final ChangeLog changes;
    private final IdentityService identities;
    private final SqlDialect dialect;
    public DirectoryAccess(JdbcTemplate jdbc, ChangeLog changes, IdentityService identities, SqlDialect dialect) {
        this.jdbc = jdbc; this.changes = changes; this.identities = identities; this.dialect = dialect;
    }
    public Policy policy(String client) {
        return jdbc.query("SELECT * FROM uc_application_policy WHERE client_id=?", (r,n) ->
                new Policy(client, dialect.decodeList(r, "sources"),
                        Set.copyOf(dialect.decodeList(r, "fields")), r.getLong("policy_version")), client)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "No directory policy for this application"));
    }
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public Policy snapshotPolicy(String client) {
        jdbc.queryForList("SELECT client_id FROM uc_application_policy WHERE client_id=? " + dialect.shareLock(), client);
        return policy(client);
    }
    @Transactional
    public Policy update(String client, List<String> sources, Set<String> fields, String actor) {
        if (sources == null || sources.size() > 100 || sources.stream().anyMatch(s -> s == null || s.isBlank() || s.length()>100)
                || fields == null || !USER_FIELDS.containsAll(fields) || !fields.contains("id")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid directory scope or fields");
        }
        if (jdbc.queryForObject("SELECT count(*) FROM oauth2_registered_client WHERE client_id=?", Integer.class, client) != 1) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown application");
        }
        jdbc.update(dialect.mysql() ? """
                INSERT INTO uc_application_policy(client_id,sources,fields) VALUES (%s,%s,%s)
                ON DUPLICATE KEY UPDATE sources=VALUES(sources),fields=VALUES(fields),
                policy_version=policy_version+1
                """.formatted("?", dialect.listPlaceholder(), dialect.listPlaceholder()) : """
                INSERT INTO uc_application_policy(client_id,sources,fields) VALUES (?,?::text[],?::text[])
                ON CONFLICT(client_id) DO UPDATE SET sources=EXCLUDED.sources,fields=EXCLUDED.fields,
                policy_version=uc_application_policy.policy_version+1
                """, client, dialect.encodeList(sources), dialect.encodeList(fields.stream().sorted().toList()));
        identities.audit(actor, "application.directory-policy.changed", client, "SUCCESS");
        return policy(client);
    }
    public record Policy(String clientId, List<String> sources, Set<String> fields, long version) {}
}
