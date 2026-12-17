package com.ciic.platform;

import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** One ordered, deployment-enrolled port-443 pair for both attribution evidence and preview I/O. */
final class LegacyMcpProtectedReplicaPair {
    private final List<URI> origins;
    private final String digest;

    LegacyMcpProtectedReplicaPair(List<URI> origins) {
        if (origins==null||origins.size()!=2) throw invalid();
        this.origins=List.copyOf(origins);
        var first=literal(this.origins.get(0));
        var second=literal(this.origins.get(1));
        if (first.equals(second)) throw invalid();
        var hex=HexFormat.of();
        var pair="legacy-mcp-protected-pair-v1\n"+hex.formatHex(first.getAddress())+"\n"+hex.formatHex(second.getAddress());
        try {
            digest=hex.formatHex(MessageDigest.getInstance("SHA-256").digest(pair.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    List<URI> origins(){return origins;}
    String digest(){return digest;}

    private static InetAddress literal(URI origin) {
        if (!LegacyMcpRoute.origin(origin)||!"https".equals(origin.getScheme())||origin.getPort()!=443) throw invalid();
        var host=origin.getHost();
        var v6=host.startsWith("[");
        var address=LegacyMcpProtectedPreviewHttp.literal(host);
        if (v6!=(address.getAddress().length==16) || address.isAnyLocalAddress() || address.isLoopbackAddress()
            || address.isLinkLocalAddress() || address.isMulticastAddress()) throw invalid();
        // Ports spelled with leading zeroes are not accepted by the deployment witness either.
        if (!origin.getRawAuthority().equals(host+":443")) throw invalid();
        return address;
    }

    private static IllegalArgumentException invalid(){return new IllegalArgumentException("Invalid protected legacy MCP replica pair");}
    @Override public String toString(){return "Protected legacy MCP replica pair";}
}
