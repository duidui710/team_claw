package vip.mate.usercenter.identity;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vip.mate.usercenter.change.ChangeLog;
import vip.mate.usercenter.configuration.SqlDialect;

@Service
public class IdentityService {
    private final JdbcTemplate jdbc;
    private final IdentityRepository identities;
    private final ChangeLog changes;
    private final SqlDialect dialect;
    public IdentityService(JdbcTemplate jdbc, IdentityRepository identities, ChangeLog changes, SqlDialect dialect) {
        this.jdbc = jdbc; this.identities = identities; this.changes = changes; this.dialect = dialect;
    }

    @Transactional
    public CenterUser verifiedExternal(String provider, String domain, String externalId,
                                       String unionId, String displayName, String email) {
        return verifiedExternal(provider, domain, externalId, unionId, displayName, email, null);
    }

    @Transactional
    public CenterUser verifiedExternal(String provider, String domain, String externalId,
                                       String unionId, String displayName, String email, String loginName) {
        identities.lockAuthenticationPolicy();
        // Transaction-scoped lock also covers concurrent first logins.
        // No network I/O occurs while holding this lock.
        String lock = provider.length() + ":" + provider + domain.length() + ":" + domain + externalId;
        dialect.lock(jdbc, lock, 0);
        var existing = identities.external(provider, domain, externalId);
        if ("company".equals(provider) && loginName != null && !loginName.isBlank()) {
            var matches = jdbc.queryForList("""
                    SELECT id FROM uc_user WHERE source_system='mdm:ciic' AND login_name=?
                    AND active=true AND deleted=false FOR UPDATE
                    """, String.class, loginName);
            if (matches.size() > 1) throw new IllegalStateException("IAM username matches multiple active MDM people");
            if (matches.isEmpty()) throw new IllegalStateException("未找到有效的门户人员账号，请联系管理员");
            var user = identities.find(matches.getFirst()).orElseThrow();
            if (!user.effective()) throw new IllegalStateException("Identity is disabled");
            if (existing.isPresent()) {
                if (!existing.get().id().equals(user.id())) {
                    throw new IllegalStateException("IAM identity is bound to a different person; account reuse requires binding review");
                }
                return user;
            }
            jdbc.update("INSERT INTO uc_external_identity(provider,identity_domain,external_id,user_id,union_id) VALUES (?,?,?,?,?)",
                    provider, domain, externalId, user.id(), unionId);
            audit("upstream:" + provider, "identity.linked_by_login_name", user.id(), "SUCCESS");
            return user;
        }
        if (existing.isPresent()) {
            var user = existing.get();
            if ("company".equals(provider) && "mdm:ciic".equals(user.sourceSystem())) {
                throw new IllegalStateException("IAM loginName is required for an MDM identity");
            }
            if (!user.effective()) throw new IllegalStateException("Identity is disabled");
            return user;
        }
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO uc_user(id,source_system,login_name,display_name,email,category,active)
                VALUES (?,?,?,?,?,'TEST',true)
                """, id, "test:" + provider, id, displayName, email);
        jdbc.update("""
                INSERT INTO uc_external_identity(provider,identity_domain,external_id,user_id,union_id)
                VALUES (?,?,?,?,?)
                """, provider, domain, externalId, id, unionId);
        changes.append("USER", id, 1, "test:" + provider, "CREATED");
        audit("upstream:" + provider, "identity.created", id, "TEST");
        return identities.find(id).orElseThrow();
    }

    @Transactional
    public CenterUser setActive(String id, boolean active, String actor) {
        identities.lockAuthenticationPolicy();
        CenterUser before = identities.lock(id);
        if (before.active() == active) return before;
        jdbc.update("""
                UPDATE uc_user SET active = ?, state_version = state_version + 1,
                credential_epoch = credential_epoch + ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?
                """, active, active ? 0 : 1, id);
        changes.append("USER", id, before.stateVersion() + 1, before.sourceSystem(), active ? "ENABLED" : "DISABLED");
        audit(actor, active ? "identity.enabled" : "identity.disabled", id, "SUCCESS");
        return identities.find(id).orElseThrow();
    }

    public void audit(String actor, String action, String target, String result) {
        jdbc.update("INSERT INTO uc_audit(actor,action,target,result) VALUES (?,?,?,?)", actor, action, target, result);
    }
}
