package com.ciic.platform;

import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class DesktopArtifactResolutionTest {
    @Test void mapsOnlyTheOptInDigestPinnedDesktopStore() {
        var artifact="/"+"a".repeat(64)+".wasm";
        var gatewayUri=URI.create("http://host.docker.internal:18971"+artifact);
        assertEquals(URI.create("http://127.0.0.1:18971"+artifact),TrialPluginArtifact.desktopDownload(gatewayUri,true));
        assertEquals(gatewayUri,TrialPluginArtifact.desktopDownload(gatewayUri,false));
        for(var url:List.of("https://host.docker.internal:18971"+artifact,"http://host.docker.internal:18972"+artifact,
                "http://host.docker.internal:18971"+artifact+"?override=true","http://host.docker.internal:18971/sub"+artifact,
                "http://other.example:18971"+artifact)) {
            var different=URI.create(url);
            assertEquals(different,TrialPluginArtifact.desktopDownload(different,true));
        }
    }
}
