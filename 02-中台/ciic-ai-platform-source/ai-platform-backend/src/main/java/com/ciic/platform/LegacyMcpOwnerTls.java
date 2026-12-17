package com.ciic.platform;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/** Reads only explicit, independently provisioned trust. No Java default trust, implicit key
 * identity, or permission to fetch new trust material. Only the deployment launcher may call this. */
final class LegacyMcpOwnerTls {
    private static final int MAX_STORE_BYTES = 256 * 1024;
    private static final int MAX_ANCHORS = 16;

    // The caller owns and clears the supplied password arrays. Never include these in diagnostics.
    record Store(Path path, char[] password) {
        @Override public String toString() { return "Legacy MCP PKCS12 material"; }
    }
    record Inbound(InetSocketAddress bind, Store identity, Store clientTrust, Set<String> gatewayPins) { }

    static LegacyMcpProtectedOwner.Settings prepare(LegacyMcpGuardedExchange.Deployment deployment,
            Inbound signer, Inbound target, String signerAuthority, String signerPath, Store businessTrust)
            throws IOException {
        try {
            var signerAnchors = anchors(signer.clientTrust());
            var targetAnchors = anchors(target.clientTrust());
            var businessAnchors = anchors(businessTrust);
            var signerIdentity = identity(signer.identity());
            var targetIdentity = identity(target.identity());
            // Compare public keys, not just filenames, store objects or certificate encodings.
            // Reissued and cross-signed forms of the same trust key are not independent.
            if (!Collections.disjoint(signerAnchors.publicKeys(), targetAnchors.publicKeys())
                || !Collections.disjoint(signerAnchors.publicKeys(), businessAnchors.publicKeys())
                || !Collections.disjoint(targetAnchors.publicKeys(), businessAnchors.publicKeys())
                || signerIdentity.publicKey().equals(targetIdentity.publicKey())) {
                throw new GeneralSecurityException("Reused deployment trust");
            }
            return new LegacyMcpProtectedOwner.Settings(deployment,
                listener(signer, signerIdentity, signerAnchors), listener(target, targetIdentity, targetAnchors),
                signerAuthority, signerPath, context(null, businessAnchors));
        } catch (IOException | GeneralSecurityException | IllegalArgumentException | NullPointerException badMaterial) {
            // JDK/FS errors may contain identities, file paths, and provider diagnostics.
            throw new IOException("Legacy MCP deployment trust is missing or invalid");
        }
    }

    record LeafTls(SSLContext context, String leafSha256) { }

    static LeafTls ownerContext(Store identity, Store trust) throws IOException {
        try {
            var key = identity == null ? null : identity(identity);
            return new LeafTls(context(key, anchors(trust)), key == null ? null : key.leafSha256());
        } catch (IOException | GeneralSecurityException | RuntimeException unavailable) {
            throw new IOException("Private MCP trust material is missing or invalid");
        }
    }

    private record Identity(KeyManagerFactory manager, String publicKey, String leafSha256) { }
    private record Anchors(TrustManagerFactory manager, Set<String> publicKeys) { }

    private static LegacyMcpPrivateHttp.Listener listener(Inbound config, Identity identity, Anchors anchors)
            throws GeneralSecurityException {
        return new LegacyMcpPrivateHttp.Listener(config.bind(), context(identity, anchors), config.gatewayPins());
    }

    private static SSLContext context(Identity identity, Anchors anchors) throws GeneralSecurityException {
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(identity == null ? new javax.net.ssl.KeyManager[0] : identity.manager().getKeyManagers(),
            anchors.manager().getTrustManagers(), null);
        return tls;
    }

    private static Identity identity(Store input) throws GeneralSecurityException, IOException {
        KeyStore store = read(input);
        List<String> names = Collections.list(store.aliases());
        if (names.size() != 1 || !(store.getKey(names.getFirst(), input.password()) instanceof PrivateKey))
            throw new GeneralSecurityException("Expected one server identity");
        Certificate[] chain = store.getCertificateChain(names.getFirst());
        if (chain == null || chain.length < 1 || chain.length > MAX_ANCHORS)
            throw new GeneralSecurityException("Invalid server certificate chain");
        for (Certificate cert : chain) publicKey(cert);
        var manager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        manager.init(store, input.password());
        return new Identity(manager, publicKey(chain[0]),
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded())));
    }

    private static Anchors anchors(Store input) throws GeneralSecurityException, IOException {
        KeyStore store = read(input);
        List<String> names = Collections.list(store.aliases());
        if (names.isEmpty() || names.size() > MAX_ANCHORS) throw new GeneralSecurityException("Invalid trust size");
        Set<String> keys = new HashSet<>();
        for (String name : names) {
            if (!store.isCertificateEntry(name)) throw new GeneralSecurityException("Trust must be cert-only");
            keys.add(publicKey(store.getCertificate(name)));
        }
        var manager = TrustManagerFactory.getInstance("PKIX");
        manager.init(store);
        return new Anchors(manager, Set.copyOf(keys));
    }

    private static String publicKey(Certificate value) throws GeneralSecurityException {
        if (!(value instanceof X509Certificate cert)) throw new GeneralSecurityException("Invalid X.509 certificate");
        cert.checkValidity();
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(cert.getPublicKey().getEncoded()));
    }

    private static KeyStore read(Store input) throws GeneralSecurityException, IOException {
        if (input == null || input.password() == null || input.password().length == 0
            || input.password().length > 1024 || !Files.isRegularFile(input.path())) {
            throw new IOException("Missing trust material");
        }
        byte[] bytes;
        try (var file = Files.newInputStream(input.path())) { bytes = file.readNBytes(MAX_STORE_BYTES + 1); }
        try {
            if (bytes.length == 0 || bytes.length > MAX_STORE_BYTES) throw new IOException("Invalid trust material size");
            KeyStore store = KeyStore.getInstance("PKCS12");
            store.load(new ByteArrayInputStream(bytes), input.password());
            return store;
        } finally { Arrays.fill(bytes, (byte) 0); }
    }

    private LegacyMcpOwnerTls() { }
}
