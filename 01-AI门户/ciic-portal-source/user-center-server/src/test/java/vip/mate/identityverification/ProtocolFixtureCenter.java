package vip.mate.identityverification;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import com.fasterxml.jackson.databind.ObjectMapper;
import vip.mate.usercenter.UserCenterApplication;
import vip.mate.usercenter.application.DirectoryAccess;
import vip.mate.usercenter.authentication.UpstreamIdentityProvider;
import vip.mate.usercenter.identity.IdentityService;
import vip.mate.usercenter.organization.VersionedDirectoryService;

/** Explicit extra-classpath launcher for local HTTP protocol acceptance. Never packaged in the service. */
public class ProtocolFixtureCenter {
    private static String tag;
    private static Path root;
    public static void main(String[] args) throws Exception {
        if(args.length!=0)throw new IllegalArgumentException("Fixture accepts no property overrides");
        tag=System.getenv("UC_PROTOCOL_FIXTURE_TAG");
        if (!"local-only".equals(System.getenv("UC_PROTOCOL_FIXTURE_ENABLED")) || tag==null || !tag.matches("[a-f0-9]{10}"))
            throw new IllegalArgumentException("Explicit isolated protocol fixture required");
        root=Path.of(System.getenv("UC_PROTOCOL_FIXTURE_ROOT")).toRealPath();
        if (!root.getFileName().toString().equals("protocol-"+tag)
                || !root.getParent().toString().endsWith("/.runtime/user-center")
                || !"http://localhost:19098".equals(System.getenv("UC_ISSUER"))
                || !"19098".equals(System.getenv("UC_PORT"))
                || !"127.0.0.1".equals(System.getenv("SERVER_ADDRESS"))
                || !("jdbc:postgresql://localhost:55432/uc_protocol_"+tag).equals(System.getenv("UC_DB_URL")))
            throw new IllegalArgumentException("Fixture must use its named loopback environment");
        SpringApplication.run(new Class<?>[]{UserCenterApplication.class, FixtureConfiguration.class},args);
    }

    @Configuration(proxyBeanMethods=false)
    public static class FixtureConfiguration {
        @Bean org.springframework.boot.web.servlet.FilterRegistrationBean<jakarta.servlet.Filter> refreshCounter(){
            var count=new java.util.concurrent.atomic.AtomicLong();
            jakarta.servlet.Filter filter=(request,response,chain)->{
                var http=(jakarta.servlet.http.HttpServletRequest)request;
                if("POST".equals(http.getMethod()) && "refresh_token".equals(http.getParameter("grant_type"))){
                    synchronized(count){Files.writeString(root.resolve("refresh-count"),Long.toString(count.incrementAndGet()));}
                }
                chain.doFilter(request,response);
            };
            var registration=new org.springframework.boot.web.servlet.FilterRegistrationBean<>(filter);registration.setOrder(-101);registration.addUrlPatterns("/oauth2/token");return registration;
        }
        @Bean UpstreamIdentityProvider protocolFixture() {
            return new UpstreamIdentityProvider() {
                private final ConcurrentHashMap<String,Long> codes=new ConcurrentHashMap<>();
                public String id(){return "company";}
                public String identityDomain(){return "fixture:protocol:"+tag;}
                public String displayName(){return "协议替身（非公司认证）";}
                public String authorizeUrl(String state){
                    codes.entrySet().removeIf(e->e.getValue()<System.currentTimeMillis());
                    String code=UUID.randomUUID().toString();codes.put(code,System.currentTimeMillis()+30000);
                    return "http://localhost:19098/login/upstream/company/callback?state="+state+"&code="+code;
                }
                public ExternalIdentity resolve(String code){
                    Long deadline=codes.remove(code);
                    if(deadline==null || deadline<System.currentTimeMillis())throw new IllegalArgumentException("Expired fixture code");
                    return new ExternalIdentity(id(),identityDomain(),"fixture-person-"+tag,null,"协议测试用户",null,null);
                }
            };
        }
        @Bean Seed seed(IdentityService identities,DirectoryAccess access,VersionedDirectoryService directory,JdbcTemplate jdbc,ObjectMapper json){return new Seed(identities,access,directory,jdbc,json);}
    }
    public record Seed(IdentityService identities,DirectoryAccess access,VersionedDirectoryService directory,JdbcTemplate jdbc,ObjectMapper json) {
        @EventListener(ApplicationReadyEvent.class)
        public void ready() throws Exception {
            Path manifest=root.resolve("fixture.json");
            if(Files.exists(manifest)){
                String user=json.readTree(Files.readString(manifest)).path("centerUserId").asText();
                int count=jdbc.queryForObject("SELECT count(*) FROM uc_external_identity e JOIN uc_user u ON u.id=e.user_id WHERE e.provider='company' AND e.identity_domain=? AND e.external_id=? AND u.id=? AND u.category='TEST'",Integer.class,
                        "fixture:protocol:"+tag,"fixture-person-"+tag,user);
                if(count!=1)throw new IllegalStateException("Restart fixture does not match its isolated database");
                // Restart must not re-admit, re-enable, rebind or change scopes.
                readyMarker();return;
            }
            var user=identities.verifiedExternal("company","fixture:protocol:"+tag,"fixture-person-"+tag,null,"协议测试用户",null);
            for(String client:List.of("portal-directory","sample-directory"))access.update(client,List.of("test:company","test:mdm"),
                    Set.of("id","displayName","loginName","category","active","stateVersion","credentialEpoch","organizationPending"),"protocol-fixture");
            var org=directory.organization(new VersionedDirectoryService.Organization("test:mdm","fixture-org","协议测试组织",null,"COMPANY",true,false,1L),"protocol-fixture");
            var person=directory.person(new VersionedDirectoryService.Person("test:mdm","fixture-person","fixture-directory-person","协议目录测试用户",null,"fixture-org",null,true,false,1L),"protocol-fixture");
            Files.createFile(manifest,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            Files.writeString(manifest,"{\"companyLoginVerified\":false,\"centerUserId\":\""+user.id()+"\",\"organizationId\":\""+org.id()+"\",\"directoryPersonId\":\""+person.id()+"\"}");
            readyMarker();
        }
        private void readyMarker() throws Exception {
            String boot=System.getenv("UC_PROTOCOL_FIXTURE_BOOT");
            if(boot==null || !boot.matches("[a-f0-9]{10}"))throw new IllegalArgumentException("Explicit boot marker required");
            Files.writeString(root.resolve("refresh-count"),"0");
            Files.createFile(root.resolve("ready-"+boot),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        }
    }
}
