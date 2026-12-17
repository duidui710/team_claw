package com.ciic.platform;

import java.io.IOException;
import java.time.Duration;
import java.util.Collections;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.SSLContext;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

/** Runtime assembly for one trusted mount. Both listeners share the in-process proof and session
 * owner; neither is registered on the public Market listener. This is not release admission or a
 * multi-instance lease. The launcher must supply independently provisioned trust and one owner,
 * and the DataSource must point at the committed primary with bounded connection/network waits. */
final class LegacyMcpProtectedOwner implements AutoCloseable {
    private static final Duration FIRST_ENDPOINT = Duration.ofSeconds(4);
    private static final Duration STREAM_LIFETIME = Duration.ofMinutes(10);
    private static final int MAX_STREAMS = 32;

    record Settings(LegacyMcpGuardedExchange.Deployment deployment,
                    LegacyMcpPrivateHttp.Listener signer, LegacyMcpPrivateHttp.Listener target,
                    String signerAuthority, String signerPath, SSLContext businessTrust) {
        Settings {
            Objects.requireNonNull(deployment);
            Objects.requireNonNull(signer);
            Objects.requireNonNull(target);
            if (signer.bind().getPort() == 0 || target.bind().getPort() == 0 || signer.bind().equals(target.bind())
                || signer.tls() == target.tls() || businessTrust == null
                || businessTrust == signer.tls() || businessTrust == target.tls()
                || !Collections.disjoint(signer.gatewayPins(), target.gatewayPins())
                || !LegacyMcpGuardedExchange.authority(signerAuthority)
                || signerAuthority.equals(deployment.publicAuthority()) || signerAuthority.equals(deployment.targetAuthority())
                || !LegacyMcpRoute.safePath(signerPath) || "/".equals(signerPath)
                || !"https".equals(deployment.businessOrigin().getScheme())) {
                throw new IllegalArgumentException("Legacy MCP owner requires distinct private trust and fixed endpoints");
            }
        }
    }

    private final LegacyMcpPrivateHttp listeners;
    private final LegacyMcpBusinessTransport business;
    private final AtomicBoolean closed = new AtomicBoolean();

    private LegacyMcpProtectedOwner(LegacyMcpPrivateHttp listeners, LegacyMcpBusinessTransport business) {
        this.listeners = listeners;
        this.business = business;
    }

    static LegacyMcpProtectedOwner start(Settings settings, DataSource committedPrimary, KeyVault vault,
                                         String businessBearer) throws IOException {
        return start(settings,committedPrimary,vault,businessBearer,null);
    }

    static LegacyMcpProtectedOwner start(Settings settings, DataSource committedPrimary, KeyVault vault,
                                         String businessBearer, LegacyMcpProtectedReleaseBinding.Owner enrolled) throws IOException {
        return start(settings,committedPrimary,vault,businessBearer,enrolled,null);
    }

    static LegacyMcpProtectedOwner start(Settings settings, DataSource committedPrimary, KeyVault vault,
                                         String businessBearer,LegacyMcpProtectedReleaseBinding.Owner enrolled,
                                         String witnessPin) throws IOException {
        if(witnessPin!=null && enrolled==null) throw new IllegalArgumentException("Witness requires a sealed target owner");
        var generation=KeyVault.id("target");
        var jdbc = new JdbcTemplate(Objects.requireNonNull(committedPrimary));
        jdbc.setQueryTimeout(3);
        var access = new LegacyMcpCommittedAccess(jdbc, Objects.requireNonNull(vault));
        var sessions = new LegacyMcpSessions(System::nanoTime, STREAM_LIFETIME, MAX_STREAMS);
        var proofs = new LegacyMcpGuardedExchange(access, sessions, settings.deployment());
        var probe = enrolled==null ? null : probeExchange(settings,enrolled,jdbc,vault,witnessPin==null?null:generation);
        var requests = new LegacyMcpPrivateRequests(proofs,settings.signerAuthority(),settings.signerPath(),probe);
        var business = new LegacyMcpBusinessTransport(settings.deployment(), settings.businessTrust(), businessBearer,
            FIRST_ENDPOINT);
        try {
            var listeners = new LegacyMcpPrivateHttp(settings.signer(), settings.target(), requests, business,
                sessions, settings.deployment(), MAX_STREAMS, FIRST_ENDPOINT, STREAM_LIFETIME,witnessPin,generation);
            return new LegacyMcpProtectedOwner(listeners, business);
        } catch (IOException | RuntimeException failed) {
            business.close();
            throw failed;
        }
    }

    private static LegacyMcpReleaseProbeExchange probeExchange(Settings settings,
            LegacyMcpProtectedReleaseBinding.Owner enrolled, JdbcTemplate jdbc, KeyVault vault,String generation) {
        var deployment=settings.deployment();
        var mount=deployment.mount();
        var route=deployment.route();
        var base="/".equals(route.upstreamPrefix()) ? "" : route.upstreamPrefix();
        var expected=new LegacyMcpProtectedReleaseBinding.Mount(mount.capabilityId(),mount.revisionId(),mount.interfaceId(),
            mount.path(),deployment.publicAuthority(),route.upstreamPrefix(),base+route.sseSuffix(),deployment.businessOrigin());
        if (!expected.equals(enrolled.mount()) || !settings.signerAuthority().equals(enrolled.signer().host())
                || !deployment.targetAuthority().equals(enrolled.target().host())
                || settings.signer().bind().getPort()!=enrolled.signer().port()
                || settings.target().bind().getPort()!=enrolled.target().port()
                || !settings.signerPath().equals(enrolled.signerPath())
                || !deployment.targetPrefix().equals(enrolled.targetPrefix()))
            throw new IllegalArgumentException("Legacy MCP probe enrollment does not match the private owner");
        return new LegacyMcpReleaseProbeExchange(enrolled,new LegacyMcpReleaseProbePermit(jdbc,vault),System::nanoTime,generation);
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        try { listeners.close(); }
        finally { business.close(); }
    }
}
