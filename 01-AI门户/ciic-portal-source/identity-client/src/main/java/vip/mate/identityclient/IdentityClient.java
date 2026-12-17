package vip.mate.identityclient;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/** HTTP contracts only: no center entities, SQL, application permissions, or upstream credentials. */
public final class IdentityClient {
    private static final long STATUS_TTL_NANOS=Duration.ofSeconds(15).toNanos();
    private final URI issuer;
    private final String clientId;
    private final String clientSecret;
    private final HttpClient http;
    private final ObjectMapper json=new ObjectMapper();
    private final LongSupplier nanos;
    private final ConcurrentHashMap<String,CachedState> states=new ConcurrentHashMap<>();
    private volatile ServiceToken serviceToken;

    public IdentityClient(URI issuer,String clientId,String clientSecret) {
        this(issuer,clientId,clientSecret,HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER).build(),System::nanoTime);
    }
    IdentityClient(URI issuer,String clientId,String clientSecret,HttpClient http,LongSupplier nanos) {
        if (issuer.getHost()==null || issuer.getUserInfo()!=null || issuer.getQuery()!=null || issuer.getFragment()!=null
                || !("https".equals(issuer.getScheme()) || ("http".equals(issuer.getScheme())
                && List.of("localhost","127.0.0.1","[::1]").contains(issuer.getHost())))) {
            throw new IllegalArgumentException("Identity issuer requires HTTPS or loopback HTTP");
        }
        if (clientId==null || clientId.isBlank() || clientSecret==null || clientSecret.isBlank()) {
            throw new IllegalArgumentException("An application's directory client credentials are required");
        }
        this.issuer=issuer;this.clientId=clientId;this.clientSecret=clientSecret;this.http=http;this.nanos=nanos;
    }

    public IdentityState state(String id) { return state(id,false); }
    public IdentityState state(String id,boolean fresh) {
        validateId(id);
        long now=nanos.getAsLong();
        var cached=states.get(id);
        if (!fresh && cached!=null && now<cached.expiresAt()) return cached.state();
        CachedState result=states.compute(id,(key,previous)->{
            long started=nanos.getAsLong();
            if (!fresh && previous!=null && started<previous.expiresAt()) return previous;
            JsonNode rows=request("/api/v1/identity/states:batch","POST",Map.of("ids",List.of(id)));
            if (!rows.isArray()) throw new Unavailable("invalid_identity_response");
            for (JsonNode row:rows) if (id.equals(row.path("id").asText())) {
                if (!row.path("credentialEpoch").canConvertToLong() || !row.path("stateVersion").canConvertToLong()
                        || row.path("credentialEpoch").longValue()<1 || row.path("stateVersion").longValue()<1
                        || !row.path("effective").isBoolean()) throw new Unavailable("invalid_identity_response");
                return new CachedState(new IdentityState(id,row.path("effective").booleanValue(),
                        row.path("credentialEpoch").longValue(),row.path("stateVersion").longValue()),started+STATUS_TTL_NANOS);
            }
            return new CachedState(new IdentityState(id,false,-1,-1),started);
        });
        if (!result.state().effective()) states.remove(id,result);
        return result.state();
    }
    public void require(String id,long credentialEpoch) {
        var state=state(id);
        if (!state.effective() || state.credentialEpoch()!=credentialEpoch) throw new Rejected("identity_disabled_or_revoked");
    }
    public List<Map<String,Object>> users(List<String> ids) {
        if (ids.isEmpty() || ids.size()>200) throw new IllegalArgumentException("Batch size must be 1..200");
        ids.forEach(IdentityClient::validateId);
        return json.convertValue(request("/api/v1/directory/users/batch","POST",Map.of("ids",ids)),new TypeReference<>(){});
    }
    public List<Map<String,Object>> users() {
        return allPages("/api/v1/directory/users");
    }
    public List<Map<String,Object>> organizations() {
        return allPages("/api/v1/directory/orgs");
    }
    private List<Map<String,Object>> allPages(String endpoint) {
        var result=new java.util.ArrayList<Map<String,Object>>();String after="";
        while (true) {
            JsonNode page=request(endpoint+"?limit=200&after="+encode(after),"GET",null);
            if (!page.isArray()) throw new Unavailable("invalid_directory_response");
            if (page.isEmpty()) return result;
            for (JsonNode row:page) {
                if (!row.path("id").isTextual() || row.path("id").asText().compareTo(after)<=0) throw new Unavailable("invalid_directory_pagination");
                after=row.path("id").asText();result.add(json.convertValue(row,new TypeReference<>(){}));
            }
            if (page.size()<200) return result;
        }
    }
    public JsonNode snapshot(String snapshotId,int offset) {
        String suffix=snapshotId==null?"":"&snapshotId="+encode(snapshotId)+"&offset="+offset;
        return request("/api/v1/directory/snapshot?limit=200"+suffix,"GET",null);
    }
    public JsonNode changes(String cursor) {
        return request("/api/v1/changes?limit=200&cursor="+encode(cursor),"GET",null);
    }
    public JsonNode mdmAudit(String resource, Map<String,String> params) {
        if (!"portal-mdm-audit".equals(clientId)
                || !resource.matches("summary|persons|organizations|receipts(?:/[a-fA-F0-9-]{36})?"))
            throw new IllegalArgumentException("Invalid audit request");
        var query = new java.util.StringJoiner("&");
        params.forEach((key, value) -> {
            if (!key.matches("[a-z]{1,16}") || value.length()>128) throw new IllegalArgumentException("Invalid filter");
            query.add(key+"="+encode(value));
        });
        return request("/api/v1/directory/mdm/"+resource+(query.length()==0?"":"?"+query),"GET",null);
    }
    private JsonNode request(String path,String method,Object payload) {
        var builder=HttpRequest.newBuilder(endpoint(path)).timeout(Duration.ofSeconds("portal-mdm-audit".equals(clientId)?8:2))
                .header("Authorization","Bearer "+token());
        try {
            if (payload==null) builder.GET();
            else builder.header("Content-Type","application/json").method(method,HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)));
            var response=http.send(builder.build(),HttpResponse.BodyHandlers.ofString());
            if (response.statusCode()==409) throw new BaselineRequired();
            if (response.statusCode()==401) serviceToken=null;
            if (response.statusCode()!=200) throw new Unavailable("identity_http_"+response.statusCode());
            return json.readTree(response.body());
        } catch (InterruptedException e) { Thread.currentThread().interrupt();throw new Unavailable("identity_interrupted"); }
        catch (IOException e) { throw new Unavailable("identity_unreachable"); }
    }
    private String token() {
        var cached=serviceToken;
        if (cached!=null && nanos.getAsLong()<cached.expiresAt()) return cached.value();
        synchronized (this) {
            cached=serviceToken;
            if (cached!=null && nanos.getAsLong()<cached.expiresAt()) return cached.value();
            long started=nanos.getAsLong();
            String basic=Base64.getEncoder().encodeToString((encode(clientId)+":"+encode(clientSecret)).getBytes(StandardCharsets.UTF_8));
            var request=HttpRequest.newBuilder(endpoint("/oauth2/token")).timeout(Duration.ofSeconds(2))
                    .header("Authorization","Basic "+basic).header("Content-Type","application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials&scope="+
                            ("portal-mdm-audit".equals(clientId)?"mdm.audit.read":"directory.read%20identity.state.read%20changes.read"))).build();
            try {
                var response=http.send(request,HttpResponse.BodyHandlers.ofString());
                if (response.statusCode()!=200) throw new Unavailable("identity_service_authentication_failed");
                JsonNode result=json.readTree(response.body());
                long seconds=Math.min(3600,result.path("expires_in").asLong(0))-5;
                String value=result.path("access_token").asText();
                if (seconds<=0 || value.isBlank()) throw new Unavailable("invalid_service_token_response");
                serviceToken=new ServiceToken(value,started+Duration.ofSeconds(seconds).toNanos());
                return value;
            } catch (InterruptedException e) { Thread.currentThread().interrupt();throw new Unavailable("identity_interrupted"); }
            catch (IOException e) { throw new Unavailable("identity_unreachable"); }
        }
    }
    private URI endpoint(String path) { return URI.create(issuer.toString().replaceAll("/$","")+path); }
    private static String encode(String value) { return URLEncoder.encode(value,StandardCharsets.UTF_8); }
    private static void validateId(String id) {
        if (id==null || id.isBlank() || id.length()>36) throw new IllegalArgumentException("Invalid center identity ID");
    }
    public record IdentityState(String id,boolean effective,long credentialEpoch,long stateVersion) {}
    private record CachedState(IdentityState state,long expiresAt) {}
    private record ServiceToken(String value,long expiresAt) {}
    public static final class Unavailable extends RuntimeException { public Unavailable(String reason) { super(reason); } }
    public static final class Rejected extends RuntimeException { public Rejected(String reason) { super(reason); } }
    public static final class BaselineRequired extends RuntimeException { public BaselineRequired() { super("directory_baseline_required"); } }
}
