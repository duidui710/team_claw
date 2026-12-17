package com.ciic.platform;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Parser input only, not a deployable module. Optional external files exercise the same assertions. */
final class WasmVerifierFixture {
    private static final String FIXTURES = "platform.wasm.fixture.dir";

    static byte[] providedOr(String filename, String capability) throws Exception {
        var root = System.getProperty(FIXTURES);
        return root == null ? reactor(capability) : Files.readAllBytes(Path.of(root).resolve(filename));
    }

    static byte[] reactor(String capability) {
        var bytes = new ByteArrayOutputStream();
        bytes.writeBytes(new byte[]{0, 97, 115, 109, 1, 0, 0, 0});
        var exports = new ByteArrayOutputStream();
        String[] names = {"_initialize", "proxy_on_vm_start", "proxy_on_configure", "proxy_on_request_headers", "proxy_abi_version_0_2_1"};
        exports.write(names.length);
        for (String name : names) {
            text(exports, name);
            exports.write(0);
            exports.write(0);
        }
        section(bytes, 7, exports);
        if (capability != null) {
            var marker = new ByteArrayOutputStream();
            text(marker, "platform-capabilities");
            marker.writeBytes(capability.getBytes(StandardCharsets.UTF_8));
            section(bytes, 0, marker);
        }
        return bytes.toByteArray();
    }

    private static void text(ByteArrayOutputStream out, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.write(bytes.length);
        out.writeBytes(bytes);
    }

    private static void section(ByteArrayOutputStream out, int kind, ByteArrayOutputStream payload) {
        if (payload.size() >= 128) throw new IllegalArgumentException("Fixture requires single-byte lengths");
        out.write(kind);
        out.write(payload.size());
        out.writeBytes(payload.toByteArray());
    }

    private WasmVerifierFixture() {}
}
