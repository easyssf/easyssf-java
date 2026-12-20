package org.easyssf.test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/**
 * A key with a self-signed certificate for tests with TLS: for a {@link TestTransmitter}
 * that serves {@code https}, and for a receiver that authenticates with its certificate
 * (OAuth 2.0 Mutual-TLS Client Authentication, RFC 8705). The certificate is valid for
 * {@code 127.0.0.1} and {@code localhost}, for two days.
 *
 * <p>
 * The key store is made with the {@code keytool} of the JDK that runs the tests: the JDK
 * has no public API to issue a certificate, and a key store in the sources would expire.
 */
public final class TestTlsIdentity {

    /**
     * The password of the key stores and trust stores.
     */
    public static final String PASSWORD = "changeit";

    private static final String ALIAS = "identity";

    private final String name;

    private final Path keyStoreFile;

    private final KeyStore keyStore;

    private final X509Certificate certificate;

    private TestTlsIdentity(String name, Path keyStoreFile, KeyStore keyStore, X509Certificate certificate) {
        this.name = name;
        this.keyStoreFile = keyStoreFile;
        this.keyStore = keyStore;
        this.certificate = certificate;
    }

    /**
     * Creates a key and its self-signed certificate in the PKCS12 key store
     * {@code <name>.p12} of the directory.
     * @param directory where the key store is written, a temporary directory of the test
     * @param name the common name of the certificate and the name of the file
     */
    public static TestTlsIdentity create(Path directory, String name) {
        Path file = directory.resolve(name + ".p12");
        Path keytool = Path.of(System.getProperty("java.home"), "bin", "keytool");
        try {
            Process process = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", ALIAS, "-keyalg", "EC",
                    "-groupname", "secp384r1", "-dname", "CN=" + name, "-ext", "san=ip:127.0.0.1,dns:localhost",
                    "-validity", "2", "-storetype", "PKCS12", "-keystore", file.toString(), "-storepass", PASSWORD)
                .redirectErrorStream(true)
                .start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new IllegalStateException("keytool could not create " + file + ": " + output);
            }
            KeyStore keyStore = KeyStore.getInstance("PKCS12");
            try (InputStream in = Files.newInputStream(file)) {
                keyStore.load(in, PASSWORD.toCharArray());
            }
            return new TestTlsIdentity(name, file, keyStore, (X509Certificate) keyStore.getCertificate(ALIAS));
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
        catch (IOException | GeneralSecurityException ex) {
            throw new IllegalStateException("Could not create the key store " + file, ex);
        }
    }

    public String name() {
        return this.name;
    }

    /**
     * @return the PKCS12 key store with the key and the certificate, protected by
     * {@link #PASSWORD}
     */
    public Path keyStoreFile() {
        return this.keyStoreFile;
    }

    public X509Certificate certificate() {
        return this.certificate;
    }

    /**
     * @return the private key of the certificate, an EC key of the curve P-384: for a
     * client that signs with it, a {@code private_key_jwt} assertion that names the
     * certificate for instance
     */
    public PrivateKey privateKey() {
        try {
            return (PrivateKey) this.keyStore.getKey(ALIAS, PASSWORD.toCharArray());
        }
        catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Could not read the key of " + this.keyStoreFile, ex);
        }
    }

    /**
     * @return a context that presents this certificate and trusts the given ones: for a
     * server, the certificates of its clients; for a client, the one of the server
     */
    public SSLContext sslContext(TestTlsIdentity... trusted) {
        try {
            KeyManagerFactory keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keyManagers.init(this.keyStore, PASSWORD.toCharArray());
            return sslContext(keyManagers, trusted);
        }
        catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /**
     * @return a context that presents no certificate and trusts the given ones: a client
     * that does not authenticate with a certificate
     */
    public static SSLContext trusting(TestTlsIdentity... trusted) {
        try {
            return sslContext(null, trusted);
        }
        catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /**
     * Writes a PKCS12 trust store with the given certificates, protected by
     * {@link #PASSWORD}, for a client that is configured with files.
     * @return the file
     */
    public static Path writeTrustStore(Path file, TestTlsIdentity... trusted) {
        try (OutputStream out = Files.newOutputStream(file)) {
            trustStore(trusted).store(out, PASSWORD.toCharArray());
            return file;
        }
        catch (IOException | GeneralSecurityException ex) {
            throw new IllegalStateException("Could not write the trust store " + file, ex);
        }
    }

    private static SSLContext sslContext(KeyManagerFactory keyManagers, TestTlsIdentity... trusted)
            throws GeneralSecurityException {
        TrustManagerFactory trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagers.init(trustStore(trusted));
        SSLContext context = SSLContext.getInstance("TLS");
        context.init((keyManagers != null) ? keyManagers.getKeyManagers() : null, trustManagers.getTrustManagers(),
                null);
        return context;
    }

    private static KeyStore trustStore(TestTlsIdentity... trusted) throws GeneralSecurityException {
        try {
            KeyStore trustStore = KeyStore.getInstance("PKCS12");
            trustStore.load(null, null);
            for (TestTlsIdentity identity : trusted) {
                trustStore.setCertificateEntry(identity.name, identity.certificate);
            }
            return trustStore;
        }
        catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Override
    public String toString() {
        return this.certificate.getSubjectX500Principal().getName();
    }

}
