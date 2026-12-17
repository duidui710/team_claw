package vip.mate.usercenter.organization;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.constraints.*;
import java.util.HashSet;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import vip.mate.usercenter.authentication.SecretCipher;
import vip.mate.usercenter.change.ChangeLog;
import vip.mate.usercenter.configuration.SqlDialect;
import vip.mate.usercenter.identity.IdentityRepository;
import vip.mate.usercenter.identity.IdentityService;

/** Normalized, explicitly versioned test input; not a claim of real MDM compatibility. */
@Service
public class VersionedDirectoryService {
    private final JdbcTemplate jdbc;
    private final IdentityRepository identities;
    private final IdentityService identityService;
    private final ChangeLog changes;
    private final ObjectMapper mapper;
    private final SqlDialect dialect;
    public VersionedDirectoryService(JdbcTemplate jdbc, IdentityRepository identities,
            IdentityService identityService, ChangeLog changes, ObjectMapper mapper, SqlDialect dialect) {
        this.jdbc = jdbc; this.identities = identities; this.identityService = identityService;
        this.changes = changes; this.mapper = mapper; this.dialect = dialect;
    }

    @Transactional
    public Result person(Person input, String actor) {
        testSource(input.source());
        return personInternal(input, actor, "TEST");
    }

    /** Trusted adapter entry point. The adapter fixes the source; callers cannot choose it. */
    @Transactional
    public Result mdmPerson(Person input, String actor) {
        if (!"mdm:ciic".equals(input.source())) throw new IllegalArgumentException("Invalid MDM source");
        return personInternal(input, actor, "EMPLOYEE");
    }

    private Result personInternal(Person input, String actor, String category) {
        identities.lockAuthenticationPolicy();
        lock("person:" + input.source() + ":" + input.code());
        var existing = identities.person(input.source(), input.code());
        String digest = digest(input);
        if (existing.isPresent()) {
            var old = identities.lock(existing.get().id());
            String storedDigest = jdbc.queryForObject("SELECT source_digest FROM uc_user WHERE id = ?", String.class, old.id());
            if (input.version() < old.sourceVersion()) return new Result("OLDER_IGNORED", old.id(), old.stateVersion());
            if (Objects.equals(input.version(), old.sourceVersion())) {
                if (!digest.equals(storedDigest)) throw conflict("Different content for the same source version");
                return new Result("DUPLICATE", old.id(), old.stateVersion());
            }
            // MDM may send personnel before or after IAM assigns an account; blank never clears an assigned account.
            String loginName = "mdm:ciic".equals(input.source()) && (input.loginName() == null || input.loginName().isBlank())
                    ? old.loginName() : input.loginName();
            int revoke = (old.active() && !input.active()) || (!old.deleted() && input.deleted()) ? 1 : 0;
            jdbc.update("""
                    UPDATE uc_user SET login_name=?,display_name=?,email=?,active=?,deleted=?,source_version=?,source_digest=?,
                    state_version=state_version+1,credential_epoch=credential_epoch+?,updated_at=CURRENT_TIMESTAMP WHERE id=?
                    """, loginName, input.displayName(), input.email(), input.active(), input.deleted(),
                    input.version(), digest, revoke, old.id());
            membership(old.id(), input);
            changes.append("USER", old.id(), old.stateVersion() + 1, input.source(), input.deleted() ? "DELETED" : "UPDATED");
            identityService.audit(actor, "directory.person.updated", old.id(), "SUCCESS");
            return new Result("UPDATED", old.id(), old.stateVersion() + 1);
        }
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO uc_user(id,source_system,person_code,login_name,display_name,email,category,active,deleted,source_version,source_digest)
                VALUES (?,?,?,?,?,?,?,?,?,?,?)
                """, id, input.source(), input.code(), input.loginName(), input.displayName(), input.email(), category,
                input.active(), input.deleted(), input.version(), digest);
        membership(id, input);
        changes.append("USER", id, 1, input.source(), input.deleted() ? "DELETED" : "CREATED");
        identityService.audit(actor, "directory.person.created", id, "TEST");
        return new Result("CREATED", id, 1);
    }

    @Transactional
    public Result organization(Organization input, String actor) {
        testSource(input.source());
        return organizationInternal(input, actor);
    }

    /** Trusted adapter entry point. The adapter fixes the source; callers cannot choose it. */
    @Transactional
    public Result mdmOrganization(Organization input, String actor) {
        if (!"mdm:ciic".equals(input.source())) throw new IllegalArgumentException("Invalid MDM source");
        return organizationInternal(input, actor);
    }

    private Result organizationInternal(Organization input, String actor) {
        if (input.orgCategory() != null && !java.util.Set.of("01", "02").contains(input.orgCategory())) {
            throw new IllegalArgumentException("Unknown org_category: " + input.orgCategory());
        }
        identities.lockAuthenticationPolicy();
        // Serialize hierarchy edits per source to prevent concurrent A->B / B->A cycles.
        lock("organization:" + input.source());
        var existing = jdbc.queryForList("SELECT * FROM uc_org WHERE source_system=? AND code=?", input.source(), input.code());
        String digest = digest(input);
        if (!existing.isEmpty()) {
            var old = existing.getFirst();
            long version = ((Number) old.get("source_version")).longValue();
            String id = old.get("id").toString();
            if (input.version() < version) return new Result("OLDER_IGNORED", id, version);
            if (input.version() == version) {
                if (digest.equals(old.get("source_digest"))) return new Result("DUPLICATE", id, version);
                // Older receivers omitted org_category from their digest. Permit only filling
                // that previously unknown field after verifying every legacy input field.
                var legacy = new Organization(input.source(), input.code(), input.name(),
                        input.parentCode(), input.dimension(), input.active(), input.deleted(), input.version());
                String oldCategory = (String) old.get("org_category");
                boolean legacyMatches = digest(legacy).equals(old.get("source_digest"));
                // Omitted category preserves the stored value. Retrying with or without
                // that same value must work for either historical digest format.
                if (oldCategory != null) {
                    if (oldCategory.equals(input.orgCategory()) && legacyMatches)
                        return new Result("DUPLICATE", id, version);
                    var retained = new Organization(input.source(), input.code(), input.name(),
                            input.parentCode(), input.dimension(), input.active(), input.deleted(), input.version(), oldCategory);
                    if (input.orgCategory() == null && digest(retained).equals(old.get("source_digest")))
                        return new Result("DUPLICATE", id, version);
                }
                if (old.get("org_category") == null && input.orgCategory() != null
                        && legacyMatches) {
                    jdbc.update("UPDATE uc_org SET org_category=?,source_digest=? WHERE id=?",
                            input.orgCategory(), digest, id);
                    changes.append("ORG", id, version, input.source(), "UPDATED");
                    identityService.audit(actor, "directory.organization.category_backfilled", id, "SUCCESS");
                    return new Result("UPDATED", id, version);
                }
                throw conflict("Different content for the same source version");
            }
            validateHierarchy(input);
            jdbc.update("UPDATE uc_org SET name=?,parent_code=?,dimension=?,active=?,deleted=?,source_version=?,source_digest=?,org_category=COALESCE(?,org_category) WHERE id=?",
                    input.name(), input.parentCode(), input.dimension(), input.active(), input.deleted(), input.version(), digest, input.orgCategory(), id);
            changes.append("ORG", id, input.version(), input.source(), input.deleted() ? "DELETED" : "UPDATED");
            identityService.audit(actor, "directory.organization.updated", id, "SUCCESS");
            return new Result("UPDATED", id, input.version());
        }
        validateHierarchy(input);
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO uc_org(id,source_system,code,name,parent_code,dimension,active,deleted,source_version,source_digest,org_category) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                id, input.source(), input.code(), input.name(), input.parentCode(), input.dimension(), input.active(), input.deleted(), input.version(), digest, input.orgCategory());
        changes.append("ORG", id, input.version(), input.source(), input.deleted() ? "DELETED" : "CREATED");
        identityService.audit(actor, "directory.organization.created", id, "TEST");
        return new Result("CREATED", id, input.version());
    }

    private void validateHierarchy(Organization input) {
        var visited = new HashSet<String>(); visited.add(input.code());
        String parent = input.parentCode();
        while (parent != null && !parent.isBlank()) {
            if (!visited.add(parent)) throw conflict("Organization hierarchy contains a cycle");
            var found = jdbc.queryForList("SELECT parent_code FROM uc_org WHERE source_system=? AND code=?", input.source(), parent);
            parent = found.isEmpty() ? null : (String) found.getFirst().get("parent_code");
        }
    }

    private void membership(String id, Person p) {
        jdbc.update(dialect.mysql() ? """
                INSERT INTO uc_user_org(user_id,source_system,company_code,department_code) VALUES (?,?,?,?)
                ON DUPLICATE KEY UPDATE source_system=VALUES(source_system),
                company_code=VALUES(company_code),department_code=VALUES(department_code)
                """ : """
                INSERT INTO uc_user_org(user_id,source_system,company_code,department_code) VALUES (?,?,?,?)
                ON CONFLICT(user_id) DO UPDATE SET source_system=EXCLUDED.source_system,
                company_code=EXCLUDED.company_code,department_code=EXCLUDED.department_code
                """, id, p.source(), p.companyCode(), p.departmentCode());
    }
    private void lock(String value) { dialect.lock(jdbc, value, 2); }
    private String digest(Object value) {
        try { return SecretCipher.hash(mapper.writeValueAsString(value)); }
        catch (JsonProcessingException e) { throw new IllegalArgumentException("Cannot normalize source record"); }
    }
    private static void testSource(String source) {
        if (source == null || !source.startsWith("test:")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Only explicitly marked test sources are enabled");
    }
    private static ResponseStatusException conflict(String message) { return new ResponseStatusException(HttpStatus.CONFLICT, message); }
    public record Result(String outcome, String id, long version) {}
    public record Person(@NotBlank @Size(max=100) String source, @NotBlank @Size(max=100) String code,
                         @NotBlank @Size(max=100) String loginName, @NotBlank @Size(max=200) String displayName,
                         @Email @Size(max=254) String email, @Size(max=100) String companyCode,
                         @Size(max=100) String departmentCode, boolean active, boolean deleted,
                         @NotNull @PositiveOrZero Long version) {}
    public record Organization(@NotBlank @Size(max=100) String source, @NotBlank @Size(max=100) String code,
                               @NotBlank @Size(max=200) String name, @Size(max=100) String parentCode,
                               @NotBlank @Size(max=100) String dimension, boolean active, boolean deleted,
                               @NotNull @PositiveOrZero Long version,
                               @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                               @Pattern(regexp="01|02") String orgCategory) {
        // Preserve callers and the source digest of records imported before category support.
        public Organization(String source, String code, String name, String parentCode, String dimension,
                            boolean active, boolean deleted, Long version) {
            this(source, code, name, parentCode, dimension, active, deleted, version, null);
        }
    }
}
