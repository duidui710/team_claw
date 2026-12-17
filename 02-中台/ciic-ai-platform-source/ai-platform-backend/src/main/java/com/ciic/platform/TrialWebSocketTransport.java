package com.ciic.platform;

import jakarta.annotation.PreDestroy;
import jakarta.websocket.CloseReason;
import jakarta.websocket.Endpoint;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.Session;
import java.io.IOException;
import java.net.URI;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Bridges a short browser trial through the existing authenticated gateway route. */
@Service
final class TrialWebSocketTransport {
    private static final Duration HANDSHAKE_LIMIT = Duration.ofSeconds(8);
    private static final long SESSION_LIMIT_SECONDS = 60;
    private static final long RESPONSE_LIMIT = 64L * 1024 * 1024;
    private final TrialInvocation invocation;
    private final String loopback;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        var thread = new Thread(r, "trial-websocket-deadline");
        thread.setDaemon(true);
        return thread;
    });
    private final java.util.Set<Relay> active = ConcurrentHashMap.newKeySet();

    TrialWebSocketTransport(TrialInvocation invocation, @Value("${platform.trial.websocket-gateway-url:}") String loopback) {
        this.invocation = invocation;
        this.loopback = loopback;
    }

    Relay connect(TrialInvocation.Dispatch dispatch, TrialInvocation.Intake seat, String subprotocol) {
        var relay = new Relay(dispatch, seat);
        active.add(relay);
        CompletableFuture<WebSocket> pending = null;
        try {
            String path = (String) dispatch.context().getOrDefault("trialPath", "/_platform_trial/" + dispatch.targetId());
            if (Boolean.TRUE.equals(dispatch.context().get("publishedRoute"))) PublishedTrial.path(path);
            else if (!path.matches("/_platform_trial/[A-Za-z0-9_-]{1,64}"))
                throw new ApiException(409, "TRIAL_TARGET_STALE", "试用目标路径已变化");
            String model = (String) dispatch.context().get("realtimeModel");
            String target = model == null ? path : path + "?model=" + java.net.URLEncoder.encode(model, StandardCharsets.UTF_8);
            var builder = invocation.nativeConnection.business.newWebSocketBuilder().connectTimeout(HANDSHAKE_LIMIT);
            invocation.gatewayHeaders(dispatch,target,"GET","").forEach(builder::header);
            if (!subprotocol.isEmpty()) builder.subprotocols(subprotocol);
            pending = builder.buildAsync(socketOrigin().resolve(target), relay);
            pending.get(HANDSHAKE_LIMIT.toMillis(), TimeUnit.MILLISECONDS);
            relay.deadline = timer.schedule(() -> relay.fail("TIMED_OUT"), SESSION_LIMIT_SECONDS, TimeUnit.SECONDS);
            if (relay.finished.get()) {
                relay.deadline.cancel(false);
                throw new ApiException(502, "WEBSOCKET_UPSTREAM_CLOSED", "服务在建立试用连接前已关闭");
            }
            return relay;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof WebSocketHandshakeException failure)
                relay.httpStatus = failure.getResponse().statusCode();
            relay.fail("UPSTREAM_ERROR");
            throw new ApiException(502, "WEBSOCKET_HANDSHAKE_REJECTED", "服务未接受 WebSocket 握手");
        } catch (InterruptedException | TimeoutException e) {
            if (pending != null) pending.cancel(true);
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            relay.fail("TIMED_OUT");
            throw new ApiException(504, "WEBSOCKET_HANDSHAKE_TIMEOUT", "WebSocket 握手未在时限内完成");
        } catch (RuntimeException e) {
            relay.fail("TRANSPORT_FAILED");
            throw e;
        }
    }

    URI socketOrigin() {
        if (!loopback.isBlank()) {
            if (!loopback.matches("ws://127\\.0\\.0\\.1:[1-9][0-9]{0,4}") || URI.create(loopback).getPort() > 65535)
                throw new IllegalArgumentException("Invalid local WebSocket gateway origin");
            return URI.create(loopback);
        }
        URI gateway = URI.create(invocation.nativeConnection.gateway);
        return URI.create(("https".equals(gateway.getScheme()) ? "wss://" : "ws://") + gateway.getRawAuthority());
    }

    @PreDestroy void close() {
        for (Relay relay : active) relay.fail("CANCELLED");
        timer.shutdownNow();
    }

    final class Relay extends Endpoint implements WebSocket.Listener {
        private final TrialInvocation.Dispatch dispatch;
        private final TrialInvocation.Intake seat;
        private final AtomicBoolean finished = new AtomicBoolean();
        private final AtomicLong sent = new AtomicLong();
        private final AtomicLong received = new AtomicLong();
        private volatile Session browser;
        private volatile WebSocket upstream;
        private volatile Integer httpStatus;
        private volatile ScheduledFuture<?> deadline;

        Relay(TrialInvocation.Dispatch dispatch, TrialInvocation.Intake seat) {
            this.dispatch = dispatch;
            this.seat = seat;
        }

        @Override public void onOpen(WebSocket socket) {
            upstream = socket;
            httpStatus = 101;
            if (finished.get()) socket.abort();
            // Wait until the browser receives the call ID before requesting any payloads.
        }

        @Override public void onOpen(Session session, EndpointConfig config) {
            browser = session;
            if (finished.get()) {
                closeBrowser(1011);
                return;
            }
            int limit = dispatch.admission().maxRequestBytes();
            session.setMaxTextMessageBufferSize(limit);
            session.setMaxBinaryMessageBufferSize(limit);
            session.getUserProperties().put("org.apache.tomcat.websocket.BLOCKING_SEND_TIMEOUT", 5000L);
            session.addMessageHandler(String.class, (jakarta.websocket.MessageHandler.Whole<String>) value -> {
                if (reserve(value.getBytes(StandardCharsets.UTF_8).length)) send(upstream.sendText(value, true));
            });
            session.addMessageHandler(ByteBuffer.class, (jakarta.websocket.MessageHandler.Whole<ByteBuffer>) value -> {
                if (reserve(value.remaining())) send(upstream.sendBinary(value, true));
            });
            try {
                session.getBasicRemote().sendText(CapabilityModels.encode(Map.of("callId", dispatch.admission().callId(),
                        "subprotocol", upstream.getSubprotocol())));
                upstream.request(1);
            } catch (IOException | RuntimeException e) { fail("DELIVERY_FAILED"); }
        }

        private boolean reserve(long length) {
            if (finished.get()) return false;
            if (sent.addAndGet(length) <= dispatch.admission().maxRequestBytes()) return true;
            upstream.sendClose(1000, "Trial request limit");
            closeBrowser(1009);
            finish("REQUEST_LIMIT");
            return false;
        }

        private void send(CompletableFuture<WebSocket> write) {
            // The server owns the input buffer only for this callback.
            try { write.get(5, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); fail("CANCELLED"); }
            catch (ExecutionException | TimeoutException e) { fail("TRANSPORT_FAILED"); }
        }

        @FunctionalInterface private interface Message { void deliver() throws IOException; }
        private CompletionStage<?> deliver(WebSocket socket, long bytes, Message message) {
            if (finished.get()) return null;
            if (received.addAndGet(bytes) > RESPONSE_LIMIT) {
                socket.sendClose(1000, "Trial response limit");
                closeBrowser(1009);
                finish("RESPONSE_LIMIT");
                return null;
            }
            try { message.deliver(); socket.request(1); }
            catch (IOException | RuntimeException e) { fail("DELIVERY_FAILED"); }
            return null;
        }

        @Override public CompletionStage<?> onText(WebSocket socket, CharSequence text, boolean last) {
            String value = text.toString();
            return deliver(socket, value.getBytes(StandardCharsets.UTF_8).length,
                    () -> browser.getBasicRemote().sendText(value, last));
        }

        @Override public CompletionStage<?> onBinary(WebSocket socket, ByteBuffer data, boolean last) {
            return deliver(socket, data.remaining(), () -> browser.getBasicRemote().sendBinary(data, last));
        }

        @Override public void onClose(Session session, CloseReason reason) {
            if (finished.get()) return;
            int code = reason.getCloseCode().getCode();
            if (code == 1006) { fail("CANCELLED"); return; }
            upstream.sendClose(outboundCloseCode(code), "").exceptionally(e -> { fail("TRANSPORT_FAILED"); return null; });
        }

        @Override public CompletionStage<?> onClose(WebSocket socket, int code, String reason) {
            if (finish(code == 1000 || code == 1001 || code == 1005 ? "SUCCEEDED" : "UPSTREAM_ERROR"))
                closeBrowser(outboundCloseCode(code));
            return null;
        }

        @Override public void onError(Session session, Throwable failure) { fail("DELIVERY_FAILED"); }
        @Override public void onError(WebSocket socket, Throwable failure) { fail("TRANSPORT_FAILED"); }

        private static int outboundCloseCode(int code) {
            return code == 1000 || code >= 3000 && code <= 4999 ? code : 1000;
        }

        void fail(String state) {
            if (!finish(state)) return;
            var socket = upstream;
            if (socket != null) socket.abort();
            closeBrowser(1011);
        }

        private void closeBrowser(int code) {
            var session = browser;
            if (session != null && session.isOpen()) {
                try { session.close(new CloseReason(CloseReason.CloseCodes.getCloseCode(code), "")); }
                catch (IOException ignored) { }
            }
        }

        private boolean finish(String state) {
            if (!finished.compareAndSet(false, true)) return false;
            if (deadline != null) deadline.cancel(false);
            active.remove(this);
            try { invocation.complete(dispatch, new TrialGatewayTransport.Outcome(state, httpStatus, received.get())); }
            catch (RuntimeException e) { org.slf4j.LoggerFactory.getLogger(TrialWebSocketTransport.class).warn("Trial WebSocket outcome could not be persisted"); }
            finally { seat.close(); }
            return true;
        }
    }
}
