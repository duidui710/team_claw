package com.ciic.platform;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Candidate addresses come from the deployer's read-only mount, not market user input. */
@Component
final class RestMcpDeploymentWitness {
    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
        DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).build();
    private final Path registrations;
    private final SSLContext observer;

    record Profile(String registrations, RestMcpOwnerProcess.Store identity, RestMcpOwnerProcess.Store trust) { }
    record Listener(String authority, String address, String leafSha256) {
        RestMcpOwnerAttestation.Endpoint endpoint() throws IOException {
            return new RestMcpOwnerAttestation.Endpoint(authority,
                LegacyMcpOwnerProcess.bindAddress(address,1,null).getAddress(),leafSha256);
        }
    }
    record Cluster(String host, int port) {
        Cluster {
            if (host == null || !host.contains(".") || !LegacyMcpGuardedExchange.authority(host) || host.contains(":")
                || port < 1 || port > 65535) throw new IllegalArgumentException("Invalid private REST MCP gateway cluster");
        }

        String envoyName() { return "outbound|"+port+"||"+host; }
    }

    /** A control-plane declaration tied to the exact endpoint challenged by this witness.
     * Not evidence that a serving gateway has actually loaded this cluster or its TLS settings. */
    record IssuerRoute(Listener listener, Cluster cluster) {
        IssuerRoute { Objects.requireNonNull(listener); Objects.requireNonNull(cluster); }
    }

    record Registration(Listener issuer, Listener target, Set<String> gatewayPins, Cluster issuerCluster) {
        Registration(Listener issuer, Listener target, Set<String> gatewayPins) { this(issuer,target,gatewayPins,null); }
    }

    RestMcpDeploymentWitness(@Value("${platform.capability-native.rest-mcp-observer-profile:}") String file,
                             @Value("${platform.capability-native.rest-mcp-observer-profile-sha256:}") String expected) {
        if (file.isEmpty() && expected.isEmpty()) { registrations=null; observer=null; return; }
        try {
            var raw=LegacyMcpOwnerProcess.read(file,16384);
            if (!CallContents.sha(raw).equals(expected)) throw unavailable();
            var profile=JSON.readValue(raw,Profile.class);
            var path=Path.of(profile.registrations());
            if (!path.isAbsolute() || !path.equals(path.normalize()) || !Files.isDirectory(path)) throw unavailable();
            registrations=path;
            observer=RestMcpOwnerProcess.material(Objects.requireNonNull(profile.identity()),profile.trust()).context();
        } catch (IOException | RuntimeException e) { throw new IllegalStateException("Invalid private REST MCP observer profile"); }
    }

    boolean enabled() { return observer != null; }

    List<RestMcpOwnerAttestation.Verified> verify(List<RestMcpDeploymentStore.Claimed> claims,
            RestMcpAggregateProjection.ReceiverEndpoint receiver) throws IOException {
        if (!enabled() || receiver==null || claims.isEmpty() || claims.size()>32) throw unavailable();
        var tasks=new ArrayList<Callable<RestMcpOwnerAttestation.Verified>>();
        try {
            for (var claim:claims) {
                var job=claim.request().jobId();
                var iface=claim.request().enrollment().release().interfaceId();
                if (!RestMcpDeploymentStore.jobId(job) || !RestMcpDeploymentStore.interfaceId(iface)) throw unavailable();
                var file=registrations.resolve(job+"."+iface+".json");
                var reg=JSON.readValue(LegacyMcpOwnerProcess.read(file.toString(),16384),Registration.class);
                var issuer=reg.issuer().endpoint();
                var target=reg.target().endpoint();
                if (!receiver.authority().equals(target.authority()) || issuer.authority().equals(target.authority())
                    || issuer.host().getPort()==target.host().getPort() && issuer.ip().equals(target.ip())) throw unavailable();
                tasks.add(() -> {
                    var verified=RestMcpOwnerAttestation.verify(claim,observer,issuer,target,reg.gatewayPins());
                    if (reg.issuerCluster()==null) return verified;
                    var listener=new Listener(issuer.authority(),issuer.ip().getHostAddress(),issuer.leafPin());
                    return verified.withIssuerRoute(new IssuerRoute(listener,reg.issuerCluster()));
                });
            }
            try (var pool=Executors.newVirtualThreadPerTaskExecutor()) {
                var results=new ArrayList<RestMcpOwnerAttestation.Verified>();
                for (var result:pool.invokeAll(tasks,12,TimeUnit.SECONDS)) results.add(result.get());
                return List.copyOf(results);
            }
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw unavailable(); }
        catch (Exception e) { throw unavailable(); }
    }

    private static IOException unavailable() { return new IOException("Private REST MCP deployment not confirmed"); }
}
