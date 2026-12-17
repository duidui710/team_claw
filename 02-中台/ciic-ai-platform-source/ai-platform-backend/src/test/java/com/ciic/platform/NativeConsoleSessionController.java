package com.ciic.platform;
import java.util.List;
import jakarta.servlet.http.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.web.bind.annotation.*;
// Historical session exchange fixture; not a Spring component.
final class NativeConsoleSessionController {
 final NativeConsolePrincipal principal;final HttpSessionSecurityContextRepository contexts;
 NativeConsoleSessionController(NativeConsolePrincipal principal,HttpSessionSecurityContextRepository contexts){this.principal=principal;this.contexts=contexts;}
 ResponseEntity<Void> session(String token,String cookie,HttpServletRequest request,HttpServletResponse response){
  String actor=principal.verify(token,cookie);var current=SecurityContextHolder.getContext().getAuthentication();
  if(current==null||!current.isAuthenticated()||!actor.equals(current.getName())||current.getAuthorities().stream().noneMatch(x->x.getAuthority().equals("ROLE_PLATFORM_ADMIN"))){
   request.getSession();request.changeSessionId();var context=SecurityContextHolder.createEmptyContext();context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(actor,null,List.of(new SimpleGrantedAuthority("ROLE_PLATFORM_ADMIN"))));SecurityContextHolder.setContext(context);contexts.saveContext(context,request,response);
  }
  return ResponseEntity.noContent().header("Cache-Control","no-store").build();
 }
}
