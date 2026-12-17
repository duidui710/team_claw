package com.ciic.platform;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;

/** Separate test JVM. No app keys transferred; only synthetic mount, ports and bounded counters. */
final class LegacyMcpStockGatewayOwner implements AutoCloseable {
    final Process child;
    final int signer, target;
    private final Path generation;
    private int observations;

    private LegacyMcpStockGatewayOwner(Process child, Path generation, int signer, int target) {
        this.child=child; this.generation=generation; this.signer=signer; this.target=target;
    }

    static LegacyMcpStockGatewayOwner start(Path work, LegacyMcpCommittedAccess.Mount mount, LegacyMcpRoute route,
                                           boolean replacement, int signer, int target) throws Exception {
        Path gen=Files.createDirectory(work.resolve(replacement?"owner-replacement":"owner-original"));
        var child=new ProcessBuilder(System.getProperty("java.home")+"/bin/java","-XX:ActiveProcessorCount=2","-cp",
            System.getProperty("surefire.test.class.path",System.getProperty("java.class.path")),
            LegacyMcpStockGatewayOwner.class.getName(),gen.toString(),mount.capabilityId(),mount.revisionId(),
            mount.interfaceId(),mount.path(),route.upstreamPrefix(),route.sseSuffix(),Integer.toString(signer),Integer.toString(target))
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            var ready=observe(child,gen.resolve("ready"),2,12);
            assertTrue(Arrays.stream(ready).allMatch(port->port>20000 && port<65536));
            assertNotEquals(ready[0],ready[1]);
            if (replacement) assertArrayEquals(new int[]{signer,target},ready);
            return new LegacyMcpStockGatewayOwner(child,gen,ready[0],ready[1]);
        } catch (Exception | AssertionError failure) {
            stop(child);
            throw failure;
        }
    }

    record Counts(int signer, int target, int gets, int posts, int rejected) { }

    Counts counts() throws Exception {
        int next=++observations;
        child.getOutputStream().write(1);
        child.getOutputStream().flush();
        var counts=observe(child,generation.resolve("counts-"+next),5,5);
        return new Counts(counts[0],counts[1],counts[2],counts[3],counts[4]);
    }

    private static int[] observe(Process child,Path path,int fields,int seconds) throws Exception {
        long until=System.nanoTime()+Duration.ofSeconds(seconds).toNanos();
        while (child.isAlive() && !Files.isRegularFile(path) && System.nanoTime()-until<0) Thread.sleep(20);
        assertTrue(child.isAlive() && Files.isRegularFile(path),"Isolated owner did not report "+path.getFileName());
        String raw=Files.readString(path,StandardCharsets.US_ASCII);
        assertTrue(raw.matches("(?:[0-9]{1,5}\\n){"+fields+"}"));
        return raw.lines().mapToInt(Integer::parseInt).toArray();
    }

    private static void write(Path dest,long... data) throws IOException {
        var content=new StringBuilder();
        for(long i:data) content.append(i).append('\n');
        var tmp=Files.writeString(dest.resolveSibling(dest.getFileName()+".tmp"),content,StandardOpenOption.CREATE_NEW);
        Files.move(tmp,dest,StandardCopyOption.ATOMIC_MOVE);
    }

    @Override public void close() throws Exception { stop(child); }

    private static void stop(Process child) throws Exception {
        // Deliberately do not close the pipe first: the fault is an abrupt process loss.
        if (child.isAlive()) child.destroyForcibly();
        assertTrue(child.waitFor(5,TimeUnit.SECONDS),"Isolated owner process did not exit");
        child.getOutputStream().close();
    }

    public static void main(String[] args) throws Exception {
        var gen=Path.of(args[0]);
        if (!gen.toRealPath().equals(gen) || !gen.getFileName().toString().matches("owner-(original|replacement)")
                || !Files.isRegularFile(gen.getParent().resolve("test-owner-restart")))
            throw new IllegalArgumentException("Disposable acceptance owner only");
        var harness=new LegacyMcpStockGatewayFixture(gen.getParent(),false);
        var mount=new LegacyMcpCommittedAccess.Mount(args[1],args[2],args[3],args[4]);
        var route=LegacyMcpRoute.read(mount.path(),args[5],args[5]+args[6]).orElseThrow();
        var access=new LegacyMcpCommittedAccess(new JdbcTemplate(LegacyMcpRevisionDatabaseTest.isolatedDataSource()),
            LegacyMcpRevisionDatabaseTest.fixtureVault());
        try (var fixture=new LegacyMcpSqlHttpFixture(gen,mount,route,access,harness.wiring,
                Integer.parseInt(args[7]),Integer.parseInt(args[8]))) {
            write(gen.resolve("ready"),fixture.signerPort(),fixture.targetPort());
            for (int i=1;i<=100 && System.in.read()==1;i++)
                write(gen.resolve("counts-"+i),harness.signerCount(),harness.targetCount(),fixture.gets.get(),
                    fixture.posts.get(),fixture.rejectedBusiness.get());
        }
    }
}
