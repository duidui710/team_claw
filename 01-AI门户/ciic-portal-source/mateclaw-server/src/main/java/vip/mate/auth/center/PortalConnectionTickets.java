package vip.mate.auth.center;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vip.mate.identityclient.IdentityClient;

/** Short-lived, purpose-separated tickets. Consumption is serialized by a database row lock. */
@Service
@ConditionalOnProperty(name="mateclaw.identity.mode",havingValue="user-center")
public class PortalConnectionTickets {
    public static final String CREDENTIAL_ATTR="mateclaw.centerCredential";
    public static final String TRACKING_ATTR="mateclaw.centerTracking";
    private final JdbcTemplate jdbc;private final PortalCipher cipher;private final PortalConnectionCredentials credentials;
    private final ObjectMapper json=new ObjectMapper();private final SecureRandom random=new SecureRandom();
    public PortalConnectionTickets(JdbcTemplate jdbc,PortalCipher cipher,PortalConnectionCredentials credentials){this.jdbc=jdbc;this.cipher=cipher;this.credentials=credentials;}
    public String issue(String purpose,Authentication auth,HttpServletRequest request){
        return issueEvidence(purpose,credentials.capture(auth,request));
    }
    public String issueEvidence(String purpose,PortalConnectionCredentials.Credential evidence){
        if(!Set.of("talk","desktop","screenshot").contains(purpose)) throw new IllegalArgumentException("Unknown ticket purpose");
        credentials.require(evidence);
        try {
            byte[] entropy=new byte[32];random.nextBytes(entropy);String token=Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
            String hash=hash(token);jdbc.update("INSERT INTO mate_center_ticket(token_hash,purpose,encrypted_evidence,expires_at) VALUES (?,?,?,?)",hash,purpose,
                    cipher.encrypt(json.writeValueAsString(evidence),purpose+":"+hash),java.sql.Timestamp.from(java.time.Instant.now().plusSeconds(30)));
            return token;
        }catch(java.io.IOException e){throw new IllegalStateException("Cannot encode connection evidence",e);}
    }
    @Transactional
    public PortalConnectionCredentials.Credential consume(String purpose,String token,HttpServletRequest request,boolean requireSessionCookie){
        if(token==null || token.length()!=43) throw new IdentityClient.Rejected("ticket_missing");
        String hash=hash(token);
        var rows=jdbc.queryForList("SELECT encrypted_evidence FROM mate_center_ticket WHERE token_hash=? AND purpose=? AND expires_at>CURRENT_TIMESTAMP FOR UPDATE",String.class,hash,purpose);
        if(rows.isEmpty()) throw new IdentityClient.Rejected("ticket_expired_or_consumed");
        try {
            var evidence=json.readValue(cipher.decrypt(rows.getFirst(),purpose+":"+hash),PortalConnectionCredentials.Credential.class);
            if(requireSessionCookie && evidence.sessionId()!=null && (request.getSession(false)==null || !evidence.sessionId().equals(request.getSession(false).getId()))) {
                throw new IdentityClient.Rejected("ticket_session_mismatch");
            }
            credentials.require(evidence);jdbc.update("DELETE FROM mate_center_ticket WHERE token_hash=?",hash);return evidence;
        }catch(java.io.IOException e){throw new IllegalStateException("Cannot decode connection evidence",e);}
    }
    @Scheduled(fixedDelay=60000) public void cleanup(){jdbc.update("DELETE FROM mate_center_ticket WHERE expires_at<CURRENT_TIMESTAMP");}
    private static String hash(String token){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
}
