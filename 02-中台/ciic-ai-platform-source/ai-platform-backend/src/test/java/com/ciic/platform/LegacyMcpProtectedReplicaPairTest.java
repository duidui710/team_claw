package com.ciic.platform;

import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LegacyMcpProtectedReplicaPairTest {
    @Test void matchesObserverVectorAcrossAddressFamiliesAndBindsOrder() {
        var ipv4 = URI.create("https://10.10.4.8:443");
        var ipv6 = URI.create("https://[2001:db8::9]:443");
        var pair = new LegacyMcpProtectedReplicaPair(List.of(ipv4, ipv6));
        assertEquals("96d020b948aaeb02241fe0fac983dd5d2a6839e81c876e618661132a864f7bc8", pair.digest());
        assertEquals(pair.digest(), new LegacyMcpProtectedReplicaPair(List.of(ipv4,
            URI.create("https://[2001:0DB8:0:0:0:0:0:0009]:443"))).digest());
        assertNotEquals(pair.digest(), new LegacyMcpProtectedReplicaPair(List.of(ipv6, ipv4)).digest());
        assertThrows(IllegalArgumentException.class, () -> new LegacyMcpProtectedReplicaPair(List.of(ipv6,
            URI.create("https://[2001:0DB8:0:0:0:0:0:0009]:443"))));
    }

    @Test void rejectsNonReplicaDestinations() {
        var ipv4 = URI.create("https://10.10.4.8:443");
        for (var origin : List.of("https://localhost:443", "https://127.0.0.1:443", "https://0.0.0.0:443",
             "https://169.254.1.1:443", "https://[ff02::1]:443", "https://[::ffff:a0a:409]:443",
             "https://10.10.4.9:0443", "https://10.10.4.9:444", "https://10.10.4.9:443/")) {
            assertThrows(IllegalArgumentException.class,
                () -> new LegacyMcpProtectedReplicaPair(List.of(ipv4, URI.create(origin))), origin);
        }
    }
}
