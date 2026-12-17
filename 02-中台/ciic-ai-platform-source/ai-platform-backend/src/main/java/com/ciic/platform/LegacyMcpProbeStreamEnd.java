package com.ciic.platform;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Reserved on the private probe stream. An upstream frame cannot be relayed with this event type. */
final class LegacyMcpProbeStreamEnd {
    static final String EVENT = "market-probe-withdrawn";

    private LegacyMcpProbeStreamEnd() {}

    static String data(String authorization,String endpoint) {
        try {
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(authorization.getBytes(StandardCharsets.US_ASCII),"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal((EVENT+"\n"+endpoint).getBytes(StandardCharsets.US_ASCII)));
        } catch (GeneralSecurityException impossible) { throw new IllegalStateException("Probe stream proof unavailable"); }
    }

    static boolean matches(String authorization,String endpoint,LegacyMcpReadiness.Event event) {
        return EVENT.equals(event.type()) && event.data().matches("[a-f0-9]{64}")
            && MessageDigest.isEqual(data(authorization,endpoint).getBytes(StandardCharsets.US_ASCII),
                event.data().getBytes(StandardCharsets.US_ASCII));
    }
}
