package vip.mate.auth.center;

/** A render-only session retains the caller's evidence and cannot outlive its revocation. */
public record PortalRenderPrincipal(PortalConnectionCredentials.Credential credential)
        implements java.security.Principal,java.io.Serializable {
    @Override public String getName(){return credential.username();}
}
