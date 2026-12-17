package com.ciic.platform;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LegacyMcpOwnerProcessTest {
    @TempDir Path directory;

    @Test void strictlyReadsSmallDeploymentJson() throws Exception {
        var file = directory.resolve("settings.json");
        Files.writeString(file, "{\"mount\":null,\"fingerprintKeyFile\":\"placeholder\"}");
        assertEquals("placeholder", LegacyMcpOwnerProcess.configuration(file.toString(), null, null).fingerprintKeyFile());
        for (String raw : new String[]{"{\"unknown\":1}", "{\"mount\":null,\"mount\":null}", "{} {}", "{".repeat(17*1024)}) {
            Files.writeString(file, raw);
            var rejected = assertThrows(IOException.class, () -> LegacyMcpOwnerProcess.configuration(file.toString(), null, null));
            assertEquals("Legacy MCP owner configuration is missing or invalid", rejected.getMessage());
            assertNull(rejected.getCause());
        }
    }

    private static String pin(String text) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
            .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    @Test void kubernetesRequiresTheExactPinnedConfigBeforeReadingMaterial() throws Exception {
        String spec = "{\"signer\":{\"bindIp\":\"podIPv4\",\"port\":18443},\"target\":{\"bindIp\":\"podIPv4\",\"port\":18444}}";
        var file = Files.writeString(directory.resolve("owner.json"), spec);
        String p = file.toString(), ip = "10.244.0.8", expected = pin(spec);
        assertEquals("podIPv4", LegacyMcpOwnerProcess.configuration(p, expected, ip).target().bindIp());
        assertThrows(IOException.class, () -> LegacyMcpOwnerProcess.configuration(p, null, ip));
        assertThrows(IOException.class, () -> LegacyMcpOwnerProcess.configuration(p, expected, null));
        assertThrows(IOException.class, () -> LegacyMcpOwnerProcess.configuration(p, "0".repeat(64), ip));
        Files.writeString(file, spec + "\n");
        assertThrows(IOException.class, () -> LegacyMcpOwnerProcess.configuration(p, expected, ip));
        String mixed = spec.replaceFirst("podIPv4", "127.0.0.1");
        Files.writeString(file, mixed);
        assertThrows(IOException.class, () -> LegacyMcpOwnerProcess.configuration(p, pin(mixed), ip));
        String loopback = spec.replace("podIPv4", "127.0.0.1");
        Files.writeString(file, loopback);
        assertThrows(IOException.class, () -> LegacyMcpOwnerProcess.configuration(p, pin(loopback), ip));
        assertEquals("127.0.0.1", LegacyMcpOwnerProcess.configuration(p, null, null).target().bindIp());
    }

    @Test void requiresExactlyOneExecutableWithThePinnedBytes() throws Exception {
        var jar = Files.writeString(directory.resolve("expected artifact.jar"), "abc");
        String pin = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        assertDoesNotThrow(() -> LegacyMcpOwnerProcess.verifyExecutable(pin,jar.toString()));
        assertThrows(IOException.class, () -> LegacyMcpOwnerProcess.verifyExecutable(null,jar.toString()));
        assertThrows(IOException.class, () -> LegacyMcpOwnerProcess.verifyExecutable("0".repeat(64),jar.toString()));
        assertThrows(IOException.class, () -> LegacyMcpOwnerProcess.verifyExecutable(pin,jar+java.io.File.pathSeparator+jar));
        assertThrows(IOException.class, () -> LegacyMcpOwnerProcess.verifyExecutable(pin,directory.toString()));
        Files.writeString(jar,"modified");
        assertThrows(IOException.class, () -> LegacyMcpOwnerProcess.verifyExecutable(pin,jar.toString()));
    }

    @Test void bindsBothPrivateListenersToThePodIpv4InsteadOfAWildcard() throws Exception {
        var signer = LegacyMcpOwnerProcess.bindAddress("podIPv4",18443,"10.244.0.8");
        var target = LegacyMcpOwnerProcess.bindAddress("podIPv4",18444,"10.244.0.8");
        assertEquals("10.244.0.8",signer.getAddress().getHostAddress());
        assertEquals(signer.getAddress(),target.getAddress());
        assertNotEquals(signer.getPort(),target.getPort());
        assertTrue(LegacyMcpOwnerProcess.bindAddress("127.0.0.1",18443,"10.244.0.8").getAddress().isLoopbackAddress());
        for (String invalid : new String[]{null, "", "0.0.0.0", "0.1.2.3", "127.0.0.1", "169.254.3.8", "224.10.20.30",
                "255.255.255.255", "10.244.0.08", "10.244.0.256", "::1", "gateway.fixture.invalid", " 10.244.0.8"}) {
            assertThrows(IOException.class, () -> LegacyMcpOwnerProcess.bindAddress("podIPv4",18443,invalid));
        }
        assertThrows(IOException.class, () -> LegacyMcpOwnerProcess.bindAddress("0.0.0.0",18443,"10.244.0.8"));
        assertThrows(IOException.class, () -> LegacyMcpOwnerProcess.bindAddress("podIPv4",0,"10.244.0.8"));
    }

    @Test void fixesReadOnlyDatabaseAndRequiresExplicitVerifiedTls() throws Exception {
        var secret = Files.writeString(directory.resolve("db-pass"), "synthetic-test-value\n");
        var trust = Files.writeString(directory.resolve("trust.p12"), "fixture only; not opened by config");
        var cfg = new LegacyMcpOwnerProcess.Database("primary.example.test",3306,"market","mcp_mount_read",
            secret.toString(),trust.toString(),secret.toString());
        var pool = LegacyMcpOwnerProcess.database(cfg);
        assertEquals("jdbc:mysql://primary.example.test:3306/market",pool.getJdbcUrl());
        assertTrue(pool.isReadOnly());
        assertTrue(pool.isAutoCommit());
        assertEquals("VERIFY_IDENTITY",pool.getDataSourceProperties().getProperty("sslMode"));
        assertEquals("false",pool.getDataSourceProperties().getProperty("fallbackToSystemTrustStore"));
        assertEquals(trust.toUri().toASCIIString(),pool.getDataSourceProperties().getProperty("trustCertificateKeyStoreUrl"));
        assertEquals("3500",pool.getDataSourceProperties().getProperty("socketTimeout"));
        assertEquals(6,pool.getMaximumPoolSize());
        for (String host : new String[]{"", "primary,other", "primary/other", "primary?sslMode=DISABLED", "*"}) {
            assertThrows(IOException.class, () -> LegacyMcpOwnerProcess.database(new LegacyMcpOwnerProcess.Database(
                host,cfg.port(),cfg.schema(),cfg.account(),cfg.passwordFile(),cfg.trustFile(),cfg.trustPasswordFile())));
        }
        assertThrows(IOException.class, () -> LegacyMcpOwnerProcess.database(new LegacyMcpOwnerProcess.Database(
            cfg.host(),cfg.port(),cfg.schema(),"root",cfg.passwordFile(),cfg.trustFile(),cfg.trustPasswordFile())));
        assertThrows(IOException.class, () -> LegacyMcpOwnerProcess.database(new LegacyMcpOwnerProcess.Database(
            cfg.host(),cfg.port(),cfg.schema(),cfg.account(),cfg.passwordFile(),"relative.p12",cfg.trustPasswordFile())));
    }

    @Test void invalidExplicitOwnerModeExitsWithoutSpringOrPrintingInput() throws Exception {
        Path output = directory.resolve("launch.log");
        var process = new ProcessBuilder(System.getProperty("java.home")+"/bin/java", "-XX:ActiveProcessorCount=2", "-cp",
            System.getProperty("surefire.test.class.path",System.getProperty("java.class.path")), PlatformApplication.class.getName(),
            LegacyMcpOwnerProcess.MODE+"=synthetic-sensitive-token")
            .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(process.waitFor(20,TimeUnit.SECONDS));
            assertNotEquals(0,process.exitValue());
            var log = Files.readString(output);
            assertTrue(log.contains("Legacy MCP private owner could not start"));
            assertFalse(log.contains("synthetic-sensitive-token"));
            assertFalse(log.contains("SpringApplication"));
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
