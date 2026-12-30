package org.easyssf.transmitter.spring.boot.web;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import jakarta.servlet.http.HttpServletRequest;

import org.easyssf.transmitter.http.SsfEndpointRequest;
import org.easyssf.transmitter.http.SsfEndpointResponse;
import org.easyssf.transmitter.http.SsfTransmitterEndpoints;
import org.springframework.util.Assert;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * Serves the {@link SsfTransmitterEndpoints endpoints} of the transmitters with Spring
 * MVC: transmitter metadata, JWK Set, stream management and poll delivery.
 *
 * <p>
 * Where the endpoints are is not configured: a transmitter is reached below its issuer,
 * and its metadata at {@code /.well-known/ssf-configuration} before the path of the
 * issuer (SSF 1.0, section 7.2). A request is one for a transmitter when its URL names an
 * endpoint of a transmitter that is known, {@link #matches(HttpServletRequest)}; every
 * other request is left to the application. The URL has to be the one the receiver
 * called: behind a reverse proxy the application has to honour the forwarded headers
 * ({@code server.forward-headers-strategy}).
 *
 * <p>
 * The metadata and the JWK Set may be read from a page of another origin unless
 * {@link SsfTransmitterEndpoints#setCorsEnabled(boolean)} says otherwise. Spring MVC
 * answers a preflight request before a handler sees it, and refuses it for a handler that
 * permits nothing: so this is the handler of the route and says for which requests it
 * permits what. For every other endpoint it permits nothing, so a preflight request for
 * one is refused.
 */
public class SsfTransmitterMvcEndpoints implements HandlerFunction<ServerResponse>, CorsConfigurationSource {

    private final SsfTransmitterEndpoints endpoints;

    /**
     * @param endpoints the endpoints of the transmitters, which also say how large a
     * request body may be ({@link SsfTransmitterEndpoints#setMaxRequestSize(int)})
     */
    public SsfTransmitterMvcEndpoints(SsfTransmitterEndpoints endpoints) {
        Assert.notNull(endpoints, "endpoints must not be null");
        this.endpoints = endpoints;
    }

    /**
     * Whether the request is one for an endpoint of a transmitter.
     */
    public boolean matches(HttpServletRequest request) {
        URI uri = uri(request);
        return uri != null && this.endpoints.handles(uri);
    }

    /**
     * Whether the request is one for an endpoint of a transmitter.
     */
    public boolean matches(ServerRequest request) {
        return matches(request.servletRequest());
    }

    /**
     * What a page of another origin may ask: the metadata and the JWK Set with
     * {@code GET}, from any origin and without credentials, nothing else.
     * @return {@code null} for a request that is not one for a public document
     */
    @Override
    public CorsConfiguration getCorsConfiguration(HttpServletRequest request) {
        URI uri = uri(request);
        if (uri == null || !this.endpoints.permitsCrossOrigin(uri)) {
            return null;
        }
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.addAllowedOrigin(CorsConfiguration.ALL);
        configuration.addAllowedMethod("GET");
        configuration.addAllowedHeader(CorsConfiguration.ALL);
        configuration.setMaxAge(86400L);
        return configuration;
    }

    @Override
    public ServerResponse handle(ServerRequest request) throws IOException {
        URI uri = uri(request.servletRequest());
        if (uri == null) {
            return ServerResponse.notFound().build();
        }
        byte[] body;
        try (InputStream input = request.servletRequest().getInputStream()) {
            // one byte more than is taken: the endpoints answer that with 413, and the
            // rest of a body that is too large is not read
            body = input.readNBytes(this.endpoints.getMaxRequestSize() + 1);
        }
        SsfEndpointResponse response = this.endpoints.handle(new SsfEndpointRequest(request.method().name(), uri,
                request.headers().asHttpHeaders().toSingleValueMap(),
                (body.length > 0) ? new String(body, StandardCharsets.UTF_8) : null,
                clientCertificate(request.servletRequest())));
        byte[] content = (response.body() != null) ? response.body().getBytes(StandardCharsets.UTF_8) : null;
        return ServerResponse.status(response.status()).build((servletRequest, servletResponse) -> {
            // set, not added: Spring MVC may have written Access-Control-Allow-Origin for
            // a request with an Origin already
            response.headers().forEach(servletResponse::setHeader);
            if (content != null) {
                servletResponse.setContentLength(content.length);
                servletResponse.getOutputStream().write(content);
            }
            return null;
        });
    }

    /**
     * The certificate of the TLS client, as the servlet container has it. Where a proxy
     * ends TLS the application does not see it, and a token bound to it is refused.
     */
    private static X509Certificate clientCertificate(HttpServletRequest request) {
        Object certificates = request.getAttribute("jakarta.servlet.request.X509Certificate");
        return (certificates instanceof X509Certificate[] chain && chain.length > 0) ? chain[0] : null;
    }

    /**
     * The URL as the receiver called it, {@code null} if it is none the transmitters
     * could be asked with.
     */
    private static URI uri(HttpServletRequest request) {
        String query = request.getQueryString();
        try {
            URI uri = URI.create(request.getRequestURL() + ((query != null) ? "?" + query : ""));
            return (uri.getHost() != null && uri.getRawPath() != null && !uri.getRawPath().isEmpty()) ? uri : null;
        }
        catch (IllegalArgumentException ex) {
            return null;
        }
    }

}
