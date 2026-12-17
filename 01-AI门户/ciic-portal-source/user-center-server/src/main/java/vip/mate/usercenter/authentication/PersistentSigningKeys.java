package vip.mate.usercenter.authentication;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vip.mate.usercenter.configuration.SqlDialect;

@Service
public class PersistentSigningKeys {
    private final JdbcTemplate jdbc;
    private final SecretCipher cipher;
    private final SqlDialect dialect;
    public PersistentSigningKeys(JdbcTemplate jdbc, SecretCipher cipher, SqlDialect dialect) { this.jdbc = jdbc; this.cipher = cipher; this.dialect = dialect; }

    @Transactional
    public JWKSet loadOrCreate() {
        // Dedicated lock, shared by center instances; startup does not rotate keys.
        dialect.lock(jdbc, "uc_signing_key", 0);
        var active = jdbc.queryForList("SELECT id, encrypted_jwk FROM uc_signing_key WHERE active = true");
        try {
            if (active.isEmpty()) {
                String id = UUID.randomUUID().toString();
                RSAKey generated = new RSAKeyGenerator(3072).keyID(id).generate();
                jdbc.update("INSERT INTO uc_signing_key(id,encrypted_jwk,active) VALUES (?,?,true)",
                        id, cipher.encrypt(generated.toJSONString(), "signing-key:" + id));
                return new JWKSet(generated);
            }
            var row = active.getFirst();
            RSAKey key = RSAKey.parse(cipher.decrypt(row.get("encrypted_jwk").toString(), "signing-key:" + row.get("id")));
            var previous = jdbc.query("SELECT id,encrypted_jwk FROM uc_signing_key WHERE active = false",
                    (rs, n) -> {
                        try { return RSAKey.parse(cipher.decrypt(rs.getString(2), "signing-key:" + rs.getString(1))).toPublicJWK(); }
                        catch (java.text.ParseException e) { throw new IllegalStateException(e); }
                    });
            var keys = new java.util.ArrayList<com.nimbusds.jose.jwk.JWK>();
            keys.add(key); keys.addAll(previous);
            return new JWKSet(keys);
        } catch (com.nimbusds.jose.JOSEException | java.text.ParseException e) {
            throw new IllegalStateException("Cannot load center signing keys", e);
        }
    }
}
