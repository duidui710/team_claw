package com.ciic.platform;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Rewrites the endpoint on one already-admitted upstream stream. No caller-controlled header or
 * URL enters this relay. The HTTP adapter owns the connection deadline and must close both streams. */
final class LegacyMcpSseRelay {
    private static final int MAX_FRAME_BYTES = 1024 * 1024;
    private static final int MAX_LINES = 4096;

    private LegacyMcpSseRelay() {}

    static void relay(InputStream upstream, OutputStream client, LegacyMcpSessions sessions,
                      LegacyMcpCommittedAccess.Mount mount, LegacyMcpCommittedAccess.Decision owner,
                      URI origin) throws IOException {
        relay(upstream, () -> client, sessions, mount, owner, origin);
    }

    @FunctionalInterface interface StartResponse { OutputStream start() throws IOException; }

    interface Endpoint extends AutoCloseable {
        String publicMessagePath();
        @Override void close();
    }
    @FunctionalInterface interface RegisterEndpoint { Endpoint register(String event); }
    @FunctionalInterface interface Check { void verify() throws IOException; }

    static void relay(InputStream upstream, StartResponse response, LegacyMcpSessions sessions,
                      LegacyMcpCommittedAccess.Mount mount, LegacyMcpCommittedAccess.Decision owner,
                      URI origin) throws IOException {
        relay(upstream,response,event -> sessions.register(mount,owner,origin,event),() -> {});
    }

    static void relay(InputStream upstream, StartResponse response, RegisterEndpoint register, Check check) throws IOException {
        // Deliberately delay committing even the status and headers until the endpoint is valid.
        OutputStream client = null;
        var input = new BufferedInputStream(upstream);
        var line = new ByteArrayOutputStream();
        var frame = new Frame();
        Endpoint registration = null;
        boolean first = true;
        boolean afterCr = false;
        int frameBytes = 0;
        int lines = 0;
        try {
            for (int b; (b = input.read()) != -1;) {
                if (afterCr && b == '\n') { afterCr = false; continue; }
                afterCr = b == '\r';
                if (++frameBytes > MAX_FRAME_BYTES) throw invalid();
                if (b != '\r' && b != '\n') { line.write(b); continue; }
                if (++lines > MAX_LINES) throw invalid();
                String value = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(line.toByteArray())).toString();
                line.reset();
                if (first && value.startsWith("\uFEFF")) value = value.substring(1);
                first = false;
                if (!value.isEmpty()) { frame.read(value); continue; }
                check.verify();
                if ("endpoint".equals(frame.event)) {
                    if (registration != null || frame.data.size() != 1) throw invalid();
                    try { registration = register.register(frame.data.getFirst()); }
                    catch (IllegalArgumentException | IllegalStateException rejected) { throw invalid(); }
                    client = response.start();
                    write(client, "event: endpoint\ndata: " + registration.publicMessagePath() + "\n\n");
                    client.flush();
                } else if (!frame.data.isEmpty()) {
                    if (registration == null || !(frame.event == null || "message".equals(frame.event))) throw invalid();
                    write(client, "event: message\n");
                    for (String data : frame.data) write(client, "data: " + data + "\n");
                    write(client, "\n");
                    client.flush();
                } else if (registration != null && frame.comment) {
                    // Keep the connection warm without disclosing upstream comment data.
                    write(client, ":\n\n");
                    client.flush();
                }
                frame = new Frame();
                frameBytes = 0;
                lines = 0;
            }
            if (registration == null) throw invalid();
            // Per SSE framing an incomplete final event is not dispatched.
        } finally {
            if (registration != null) registration.close();
        }
    }

    private static final class Frame {
        private String event;
        private boolean comment;
        private final List<String> data = new ArrayList<>();

        private void read(String line) throws IOException {
            if (line.startsWith(":")) { comment = true; return; }
            int split = line.indexOf(':');
            String field = split < 0 ? line : line.substring(0, split);
            String content = split < 0 ? "" : line.substring(split + 1);
            if (content.startsWith(" ")) content = content.substring(1);
            if (field.equals("data")) data.add(content);
            else if (field.equals("event")) {
                if (event != null) throw invalid();
                event = content;
            }
            // Do not forward upstream id/retry fields. Reconnecting creates a new session.
        }
    }

    private static void write(OutputStream client, String text) throws IOException {
        client.write(text.getBytes(StandardCharsets.UTF_8));
    }

    private static IOException invalid() { return new IOException("Invalid legacy MCP upstream event stream"); }
}
