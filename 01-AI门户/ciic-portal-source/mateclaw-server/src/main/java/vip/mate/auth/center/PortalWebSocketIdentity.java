package vip.mate.auth.center;

import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.util.UriComponentsBuilder;
import vip.mate.identityclient.IdentityClient;

@Service
@ConditionalOnProperty(name="mateclaw.identity.mode",havingValue="user-center")
public class PortalWebSocketIdentity {
    private final PortalConnectionTickets tickets;private final PortalConnectionCredentials credentials;private final PortalLiveConnections live;
    private final String origin;
    public PortalWebSocketIdentity(PortalConnectionTickets tickets,PortalConnectionCredentials credentials,PortalLiveConnections live,PortalIdentityProperties properties){
        this.tickets=tickets;this.credentials=credentials;this.live=live;
        var uri=java.net.URI.create(properties.publicBaseUrl());this.origin=uri.getScheme()+"://"+uri.getRawAuthority();
    }
    public boolean handshake(String purpose,String usernameAttribute,ServerHttpRequest request,ServerHttpResponse response,Map<String,Object> attributes){
        String supplied=request.getHeaders().getOrigin();
        if((supplied==null && purpose.equals("talk")) || (supplied!=null && !origin.equals(supplied)) || !(request instanceof ServletServerHttpRequest servlet)) {
            response.setStatusCode(HttpStatus.FORBIDDEN);return false;
        }
        try {
            String token=UriComponentsBuilder.fromUri(request.getURI()).build().getQueryParams().getFirst("ticket");
            var credential=tickets.consume(purpose,token,servlet.getServletRequest(),true);
            attributes.put(PortalConnectionTickets.CREDENTIAL_ATTR,credential);attributes.put(usernameAttribute,credential.username());return true;
        }catch(IdentityClient.Unavailable e){response.setStatusCode(HttpStatus.SERVICE_UNAVAILABLE);return false;}
        catch(RuntimeException e){response.setStatusCode(HttpStatus.UNAUTHORIZED);return false;}
    }
    public void established(WebSocketSession session){
        try {
            var credential=(PortalConnectionCredentials.Credential)session.getAttributes().get(PortalConnectionTickets.CREDENTIAL_ATTR);
            if(credential==null) throw new IdentityClient.Rejected("connection_evidence_missing");
            String id=live.track(credential,()->close(session));session.getAttributes().put(PortalConnectionTickets.TRACKING_ATTR,id);
        }catch(RuntimeException e){close(session);}
    }
    public boolean message(WebSocketSession session){
        try {
            var credential=(PortalConnectionCredentials.Credential)session.getAttributes().get(PortalConnectionTickets.CREDENTIAL_ATTR);
            if(credential==null) throw new IdentityClient.Rejected("connection_evidence_missing");
            credentials.require(credential);return true;
        }catch(RuntimeException e){close(session);return false;}
    }
    public void closed(WebSocketSession session){live.forget((String)session.getAttributes().get(PortalConnectionTickets.TRACKING_ATTR));}
    private static void close(WebSocketSession session){try{session.close(new CloseStatus(1008,"身份不可确认，连接已关闭"));}catch(java.io.IOException ignored){}}
}
