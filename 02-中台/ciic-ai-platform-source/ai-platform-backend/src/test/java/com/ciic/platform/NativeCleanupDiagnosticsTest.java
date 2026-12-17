package com.ciic.platform;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpResponse;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NativeCleanupDiagnosticsTest {
    private static final String PRIVATE = "private-customer-route-and-credential";
    private static final Map<String,Object> CLEANUP = Map.of("id", PRIVATE, "capability_id", PRIVATE, "phase", "CLEANUP");

    private final Logger logger = (Logger) LoggerFactory.getLogger(CapabilityNativeAdapter.class);
    private final ListAppender<ILoggingEvent> events = new ListAppender<>();

    @BeforeEach void attach() { events.start(); logger.addAppender(events); }
    @AfterEach void detach() { logger.detachAppender(events); events.stop(); }

    private String messages() {
        return String.join("\n", events.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
    }

    @Test void failedControlReadReportsStepAndHttpStatusWithoutPathsOrBody() throws Exception {
        var connection = mock(NativeGatewayConnection.class);
        var adapter = adapter(connection);
        var response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(503);
        when(response.body()).thenReturn(PRIVATE);
        when(connection.request(PRIVATE, "GET", null)).thenReturn(response);
        var failure = assertThrows(ApiException.class,
            () -> adapter.step(CLEANUP, "mcp-rest-preview-remove:" + PRIVATE, PRIVATE, before -> null, false, () -> {}));
        assertEquals("NATIVE_UNAVAILABLE", failure.code);
        assertEquals(503, failure.status);
        assertTrue(messages().contains("Native cleanup control failure step=mcp-rest-preview-remove method=GET status=503 reason=HTTP"));
        assertFalse(messages().contains(PRIVATE));
        verify(response, never()).body();
    }

    @Test void timeoutReportsNoHttpResponseAndOnlyAllowlistedStep() throws Exception {
        var connection = mock(NativeGatewayConnection.class);
        var adapter = adapter(connection);
        when(connection.request(PRIVATE, "GET", null)).thenThrow(new HttpConnectTimeoutException(PRIVATE));
        var failure = assertThrows(ApiException.class,
            () -> adapter.step(CLEANUP, PRIVATE + ":arbitrary", PRIVATE, before -> null, false, () -> {}));
        assertEquals("NATIVE_UNAVAILABLE", failure.code);
        assertTrue(messages().contains("Native cleanup control failure step=other method=GET status=0 reason=CONNECT_TIMEOUT"));
        assertFalse(messages().contains(PRIVATE));
    }

    @Test void missingReadStillReturnsAbsentButMissingDeleteIsNotASuccess() throws Exception {
        var connection = mock(NativeGatewayConnection.class);
        var adapter = adapter(connection);
        var response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(404);
        when(connection.request(PRIVATE, "GET", null)).thenReturn(response);
        when(connection.request(PRIVATE, "DELETE", null)).thenReturn(response);
        assertNull(adapter.request(PRIVATE, "GET", null));
        assertEquals("NATIVE_UNAVAILABLE",
            assertThrows(ApiException.class, () -> adapter.request(PRIVATE, "DELETE", null)).code);
        assertTrue(events.list.isEmpty());
    }

    private CapabilityNativeAdapter adapter(NativeGatewayConnection connection) {
        when(connection.ingress()).thenReturn("/ingress/");
        when(connection.wasm()).thenReturn("/wasm/");
        when(connection.bridge()).thenReturn("/bridge/");
        var catalog = new CapabilityCatalog(mock(JdbcTemplate.class), null, null, mock(PlatformTransactionManager.class));
        return new CapabilityNativeAdapter(catalog, null, connection);
    }
}
