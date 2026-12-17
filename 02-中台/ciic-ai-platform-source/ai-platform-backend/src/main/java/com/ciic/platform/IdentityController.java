package com.ciic.platform;
import java.util.*;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.*;
import org.springframework.security.core.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
@RestController
public class IdentityController {
 private final AuthenticationManager manager; private final HttpSessionSecurityContextRepository contexts;private final JdbcTemplate db;
 private final ObjectProvider<UserCenterLogin> userCenters;
 IdentityController(AuthenticationManager manager,HttpSessionSecurityContextRepository contexts,JdbcTemplate db,ObjectProvider<UserCenterLogin> userCenters){this.manager=manager;this.contexts=contexts;this.db=db;this.userCenters=userCenters;}
 record Login(@NotBlank String username,@NotBlank @Size(max=128) String password){}
 @GetMapping("/health") Map<String,Object> health(){return Map.of("status","UP","version","0.1.0-SNAPSHOT","processId",ProcessHandle.current().pid());}
 @GetMapping("/api/v1/auth/csrf") Map<String,Object> csrf(CsrfToken csrf){return Map.of("data",Map.of("headerName",csrf.getHeaderName(),"token",csrf.getToken()));}
 @GetMapping("/api/v1/auth/mode") Map<String,Object> authMode(){
  return Map.of("data",Map.of("mode",userCenters.getIfAvailable()==null?"password":"user-center"));
 }
 @PostMapping("/api/v1/auth/login") Map<String,Object> login(@Valid @RequestBody Login body,HttpServletRequest request,HttpServletResponse response){
  try{Authentication auth=manager.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(body.username,body.password));request.getSession();request.changeSessionId();var context=SecurityContextHolder.createEmptyContext();context.setAuthentication(auth);SecurityContextHolder.setContext(context);contexts.saveContext(context,request,response);return Map.of("data",Map.of("userId",auth.getName()));}catch(AuthenticationException e){throw new ApiException(401,"INVALID_CREDENTIALS","登录凭证无效");}
 }
 @GetMapping("/api/v1/me") Map<String,Object> me(Authentication auth){var rows=db.queryForList("SELECT username,role FROM platform_user WHERE id=? AND status='ACTIVE'",auth.getName());if(rows.isEmpty())throw new ApiException(401,"ACCOUNT_DISABLED","账户已停用，请重新登录");var row=rows.getFirst();return Map.of("data",Map.of("userId",auth.getName(),"username",row.get("username"),"authorities",List.of("ROLE_"+row.get("role"))));}
 @Bean ApplicationRunner bootstrap(JdbcTemplate db, PasswordEncoder passwords,
     @Value("${platform.admin-password}") String password, ObjectProvider<UserCenterLogin> userCenters) {
  return args -> {
   if (password.length() < 16) throw new IllegalStateException("Bootstrap password too short");
   if (db.queryForObject("SELECT COUNT(*) FROM platform_user", Integer.class) == 0) {
    db.update("INSERT INTO platform_user(id,username,password_hash,role) VALUES(?,?,?,'PLATFORM_ADMIN')",
        KeyVault.id("user"), "bootstrap-admin", passwords.encode(password));
   }
   var userCenter = userCenters.getIfAvailable();
   if (userCenter != null && userCenter.bindsBootstrap()) {
    var ids = db.queryForList("SELECT id FROM platform_user WHERE username='bootstrap-admin' AND role='PLATFORM_ADMIN' AND status='ACTIVE'", String.class);
    if (ids.size() != 1) throw new IllegalStateException("Active platform bootstrap administrator is required");
    userCenter.bindBootstrap(ids.getFirst());
   }
  };
 }
}
