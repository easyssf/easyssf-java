package org.easyssf.receiver.http;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;

import org.easyssf.core.http.JdkSsfHttpClient;
import org.easyssf.core.http.SsfHttpRequest;
import org.easyssf.core.http.SsfHttpResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIOException;

/**
 * The client certificate of the receiver in the TLS handshake, as OAuth 2.0 Mutual-TLS
 * Client Authentication and certificate-bound access tokens need it (RFC 8705, sections 2
 * and 3).
 */
class JdkSsfHttpClientMutualTlsTests {

    private static final char[] PASSWORD = "changeit".toCharArray();

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private static KeyStore keyStore;

    private static MutualTlsServer server;

    @BeforeAll
    static void startServer(@TempDir Path directory) throws Exception {
        keyStore = selfSignedKeyStore(directory.resolve("mtls.p12"));
        server = new MutualTlsServer(sslContext(keyStore, keyStore));
    }

    @AfterAll
    static void stopServer() throws IOException {
        server.close();
    }

    @BeforeEach
    void forgetClients() {
        server.clients().clear();
    }

    @Test
    void failsAtServerThatRequiresClientCertificateWithoutOne() throws Exception {
        // trusts the server, but has no key material to answer its certificate request
        JdkSsfHttpClient httpClient = new JdkSsfHttpClient(TIMEOUT, TIMEOUT, sslContext(null, keyStore));
        assertThatIOException().isThrownBy(() -> httpClient.execute(SsfHttpRequest.get(server.uri())));
        assertThat(server.clients()).isEmpty();
    }

    @Test
    void presentsClientCertificateOfItsSslContext() throws Exception {
        JdkSsfHttpClient httpClient = new JdkSsfHttpClient(TIMEOUT, TIMEOUT, sslContext(keyStore, keyStore));
        SsfHttpResponse response = httpClient.execute(SsfHttpRequest.get(server.uri()));
        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("{}");
        assertThat(server.clients()).containsExactly("CN=receiver");
    }

    /**
     * A key store with one self-signed certificate, which server and client both present
     * and trust. Made with the {@code keytool} of the JDK that runs the tests: the JDK
     * has no public API to issue a certificate, and a key store in the sources would
     * expire.
     */
    private static KeyStore selfSignedKeyStore(Path file) throws Exception {
        Path keytool = Path.of(System.getProperty("java.home"), "bin", "keytool");
        Process process = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "receiver", "-keyalg", "EC",
                "-groupname", "secp384r1", "-dname", "CN=receiver", "-ext", "san=ip:127.0.0.1", "-validity", "2",
                "-storetype", "PKCS12", "-keystore", file.toString(), "-storepass", new String(PASSWORD))
            .redirectErrorStream(true)
            .start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue()).as(output).isZero();
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(file)) {
            store.load(in, PASSWORD);
        }
        return store;
    }

    private static SSLContext sslContext(KeyStore keys, KeyStore trusted) throws Exception {
        KeyManagerFactory keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(keys, PASSWORD);
        TrustManagerFactory trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagers.init(trusted);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keyManagers.getKeyManagers(), trustManagers.getTrustManagers(), null);
        return context;
    }

    /**
     * Requires a client certificate and answers every request of a client that presented
     * one with an empty JSON object.
     */
    private static final class MutualTlsServer implements AutoCloseable {

        private static final String RESPONSE = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n"
                + "Content-Length: 2\r\nConnection: close\r\n\r\n{}";

        private final SSLServerSocket socket;

        private final List<String> clients = new CopyOnWriteArrayList<>();

        private final Thread thread;

        MutualTlsServer(SSLContext sslContext) throws IOException {
            this.socket = (SSLServerSocket) sslContext.getServerSocketFactory()
                .createServerSocket(0, 1, InetAddress.getLoopbackAddress());
            this.socket.setNeedClientAuth(true);
            this.thread = Thread.ofVirtual().start(() -> {
                while (!this.socket.isClosed()) {
                    try (SSLSocket connection = (SSLSocket) this.socket.accept()) {
                        InputStream in = connection.getInputStream();
                        // the request ends with an empty line
                        int last = 0;
                        for (int c = in.read(); c != -1; c = in.read()) {
                            if (c == '\n' && last == '\n') {
                                break;
                            }
                            if (c != '\r') {
                                last = c;
                            }
                        }
                        this.clients.add(connection.getSession().getPeerPrincipal().getName());
                        OutputStream out = connection.getOutputStream();
                        out.write(RESPONSE.getBytes(StandardCharsets.US_ASCII));
                        out.flush();
                    }
                    catch (IOException ex) {
                        // closed, the handshake failed or the client went away
                    }
                }
            });
        }

        URI uri() {
            return URI.create("https://127.0.0.1:" + this.socket.getLocalPort() + "/");
        }

        /**
         * The subjects of the certificates the clients presented.
         */
        List<String> clients() {
            return this.clients;
        }

        @Override
        public void close() throws IOException {
            this.socket.close();
            this.thread.interrupt();
        }

    }

}
