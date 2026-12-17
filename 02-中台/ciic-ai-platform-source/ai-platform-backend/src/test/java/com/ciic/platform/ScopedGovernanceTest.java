package com.ciic.platform;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ScopedGovernanceTest {
    @Test void normalizesNativeFormNumbersAndKeepsExplicitFalse() {
        var normalized=ScopedGovernance.form("cors",Map.of(
                "state","ACTIVE","title","Local CORS", "conditions",Map.of("domain",List.of("b.test","a.test")),
                "settings",Map.of("allow_origins",List.of("https://app.test"),"allow_credentials",false,"max_age","0")));
        assertEquals(Map.of("domain",List.of("a.test","b.test")),normalized.get("conditions"));
        assertEquals(Map.of("allow_origins",List.of("https://app.test"),"allow_credentials",false,"max_age",0),
                normalized.get("settings"));
    }

    @Test void rejectsUnsupportedFormNumbersAndActivationValues() {
        var target=Map.of("ingress",List.of("reports"));
        assertThrows(ApiException.class,()->ScopedGovernance.form("request-block",Map.of(
                "state","ACTIVE","title","Screen report","conditions",target,"settings",Map.of("blocked_code","99"))));
        assertThrows(ApiException.class,()->ScopedGovernance.form("request-block",Map.of(
                "state","UNKNOWN","title","Screen report","conditions",target,"settings",Map.of("blocked_code",451))));
    }
}
