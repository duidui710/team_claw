package vip.mate.usercenter.authentication;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.filter.OncePerRequestFilter;

import vip.mate.usercenter.configuration.SqlDialect;

/** Serializes consumption/rotation across instances, not merely within one JVM. */
public final class TokenTransactionFilter extends OncePerRequestFilter {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final SqlDialect dialect;
    public TokenTransactionFilter(JdbcTemplate jdbc, PlatformTransactionManager manager, SqlDialect dialect) {
        this.jdbc = jdbc; this.transaction = new TransactionTemplate(manager); this.dialect = dialect;
    }
    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getServletPath().isEmpty() ? request.getRequestURI().substring(request.getContextPath().length()) : request.getServletPath();
        return !("/oauth2/authorize".equals(path) || ("POST".equals(request.getMethod())
                && java.util.Set.of("/oauth2/token","/oauth2/introspect","/oauth2/revoke").contains(path)));
    }
    @Override protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        try {
            transaction.executeWithoutResult(status -> {
                String clientId=clientId(req);
                if(clientId!=null)jdbc.queryForList("SELECT l.registered_client_id FROM uc_client_lifecycle l JOIN oauth2_registered_client c ON c.id=l.registered_client_id WHERE c.client_id=? " + dialect.shareLockOf("l"),clientId);
                String value = req.getParameter("code");
                if (value == null) value = req.getParameter("refresh_token");
                if (value != null) dialect.lock(jdbc, SecretCipher.hash(value), 1);
                try { chain.doFilter(req, res); }
                catch (IOException | ServletException e) { throw new FilterFailure(e); }
            });
        } catch (FilterFailure failure) {
            if (failure.getCause() instanceof IOException io) throw io;
            throw (ServletException) failure.getCause();
        }
    }
    private static String clientId(HttpServletRequest request){
        String header=request.getHeader("Authorization");
        if(header!=null && header.regionMatches(true,0,"Basic ",0,6)){
            try{
                if(header.length()>8192)return null;
                String decoded=new String(java.util.Base64.getDecoder().decode(header.substring(6)),java.nio.charset.StandardCharsets.UTF_8);
                int colon=decoded.indexOf(':');
                return colon<0?null:java.net.URLDecoder.decode(decoded.substring(0,colon),java.nio.charset.StandardCharsets.UTF_8);
            }catch(IllegalArgumentException ex){return null;}
        }
        return request.getParameter("client_id");
    }
    private static final class FilterFailure extends RuntimeException {
        FilterFailure(Exception cause) { super(cause); }
    }
}
