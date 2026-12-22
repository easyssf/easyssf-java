package org.easyssf.transmitter;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import javax.net.ssl.SSLContext;

import org.easyssf.transmitter.http.SsfEndpointRequest;
import org.easyssf.transmitter.http.SsfEndpointResponse;
import org.easyssf.transmitter.http.SsfTransmitterEndpoints;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

/**
 * Serves {@link SsfTransmitterEndpoints} over https with the HTTP server of the JDK: the
 * binding a web framework would be in an application. The issuer of a transmitter names
 * its port, so the server is bound first and gets its endpoints afterwards.
 */
public final class TestTransmitterServer implements AutoCloseable {

    private final HttpsServer server;

    private volatile SsfTransmitterEndpoints endpoints;

    /**
     * @param sslContext the TLS identity of the transmitter
     * @param port the port to listen on, 0 for any
     */
    public TestTransmitterServer(SSLContext sslContext, int port) {
        try {
            this.server = HttpsServer.create(new InetSocketAddress(port), 0);
        }
        catch (IOException ex) {
            throw new IllegalStateException("Could not bind port " + port, ex);
        }
        this.server.setHttpsConfigurator(new HttpsConfigurator(sslContext));
        this.server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        this.server.createContext("/", this::handle);
        this.server.start();
    }

    public int port() {
        return this.server.getAddress().getPort();
    }

    /**
     * @return the issuer of a transmitter this server serves, as reached under the host
     */
    public String issuer(String host) {
        return "https://" + host + ":" + port();
    }

    public void serve(SsfTransmitterEndpoints endpoints) {
        this.endpoints = endpoints;
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            SsfTransmitterEndpoints endpoints = this.endpoints;
            if (endpoints == null) {
                exchange.sendResponseHeaders(503, -1);
                return;
            }
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            // the URL as the receiver called it: the transmitter is found by its issuer
            String query = exchange.getRequestURI().getRawQuery();
            URI uri = URI.create("https://" + exchange.getRequestHeaders().getFirst("Host")
                    + exchange.getRequestURI().getRawPath() + ((query != null) ? "?" + query : ""));
            SsfEndpointResponse response = endpoints.handle(new SsfEndpointRequest(exchange.getRequestMethod(), uri,
                    exchange.getRequestHeaders().getFirst("Authorization"), body.isEmpty() ? null : body));
            response.headers().forEach(exchange.getResponseHeaders()::set);
            if (response.body() == null) {
                exchange.sendResponseHeaders(response.status(), -1);
                return;
            }
            byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(response.status(), bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }
    }

    @Override
    public void close() {
        this.server.stop(0);
    }

}
