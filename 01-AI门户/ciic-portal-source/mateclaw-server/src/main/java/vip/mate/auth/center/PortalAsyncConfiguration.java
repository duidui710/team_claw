package vip.mate.auth.center;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.context.request.async.DeferredResultProcessingInterceptor;
import org.springframework.web.context.request.async.WebAsyncUtils;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Covers MVC DeferredResult/SseEmitter responses, regardless of which controller owns the stream. */
@Configuration
@ConditionalOnProperty(name="mateclaw.identity.mode",havingValue="user-center")
public class PortalAsyncConfiguration implements WebMvcConfigurer {
    private final PortalConnectionCredentials credentials;
    private final PortalLiveConnections connections;
    public PortalAsyncConfiguration(PortalConnectionCredentials credentials,PortalLiveConnections connections){this.credentials=credentials;this.connections=connections;}
    @Override public void addInterceptors(InterceptorRegistry registry){
        registry.addInterceptor(new HandlerInterceptor(){
            @Override public boolean preHandle(HttpServletRequest req,HttpServletResponse res,Object handler){
                var auth=SecurityContextHolder.getContext().getAuthentication();
                if(auth==null || "anonymousUser".equals(auth.getPrincipal())) return true;
                // Channel service identities have their own credentials; this guard covers employee delegation only.
                if(!(auth.getPrincipal() instanceof PortalOidcUser) && !(auth.getPrincipal() instanceof PortalRenderPrincipal) && req.getAttribute("mateclaw.pat")==null) return true;
                var evidence=credentials.capture(auth,req);
                WebAsyncUtils.getAsyncManager(req).registerDeferredResultInterceptor("portal-identity",new DeferredResultProcessingInterceptor(){
                    private String tracking;
                    @Override public <T> void preProcess(NativeWebRequest request,DeferredResult<T> result){
                        tracking=connections.track(evidence,()->result.setErrorResult(new org.springframework.web.server.ResponseStatusException(
                                org.springframework.http.HttpStatus.UNAUTHORIZED,"身份不可确认，连接已关闭")));
                    }
                    @Override public <T> void afterCompletion(NativeWebRequest request,DeferredResult<T> result){connections.forget(tracking);}
                });return true;
            }
        }).addPathPatterns("/api/**");
    }
}
