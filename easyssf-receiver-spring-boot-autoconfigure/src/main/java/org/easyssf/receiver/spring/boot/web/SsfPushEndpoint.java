package org.easyssf.receiver.spring.boot.web;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.easyssf.receiver.push.SsfPushHandler;
import org.easyssf.receiver.push.SsfPushResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.util.Assert;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * Spring MVC endpoint that receives SETs delivered using HTTP push (RFC 8935) and hands
 * them to the {@link SsfPushHandler}: at one endpoint for all transmitters, at an
 * endpoint for each of them, or both.
 */
public class SsfPushEndpoint {

    /**
     * The path variable with the name of the transmitter, for
     * {@link #handleForTransmitter(ServerRequest)}.
     */
    public static final String TRANSMITTER_NAME = "name";

    private final SsfPushHandler pushHandler;

    private final Map<String, String> issuersByName;

    public SsfPushEndpoint(SsfPushHandler pushHandler) {
        this(pushHandler, Map.of());
    }

    /**
     * @param pushHandler handles the SETs
     * @param issuersByName the issuers of the transmitters that have an endpoint of their
     * own, by their names
     */
    public SsfPushEndpoint(SsfPushHandler pushHandler, Map<String, String> issuersByName) {
        Assert.notNull(pushHandler, "pushHandler must not be null");
        Assert.notNull(issuersByName, "issuersByName must not be null");
        this.pushHandler = pushHandler;
        this.issuersByName = Map.copyOf(issuersByName);
    }

    /**
     * The endpoint for all transmitters: the issuer of the SET tells its transmitter.
     */
    public ServerResponse handle(ServerRequest request) throws IOException {
        return handle(request, null);
    }

    /**
     * The endpoint of one transmitter, named by the path variable
     * {@value #TRANSMITTER_NAME}: its {@code Authorization} header is checked before the
     * body is read, and a SET of another transmitter is rejected. A name that is not the
     * one of a transmitter that delivers by push is answered with {@code 404}.
     */
    public ServerResponse handleForTransmitter(ServerRequest request) throws IOException {
        String issuer = this.issuersByName.get(request.pathVariable(TRANSMITTER_NAME));
        if (issuer == null) {
            return ServerResponse.notFound().build();
        }
        return handle(request, issuer);
    }

    private ServerResponse handle(ServerRequest request, String transmitterIssuer) throws IOException {
        String authorization = request.headers().firstHeader(HttpHeaders.AUTHORIZATION);
        // before the body is read: only the transmitter makes the endpoint read a SET
        SsfPushResponse response = (transmitterIssuer != null)
                ? this.pushHandler.authenticate(transmitterIssuer, authorization)
                : this.pushHandler.authenticate(authorization);
        if (response == null) {
            byte[] body;
            try (InputStream input = request.servletRequest().getInputStream()) {
                body = input.readNBytes(SsfPushHandler.MAX_SET_SIZE + 1);
            }
            response = (transmitterIssuer != null) ? this.pushHandler.handle(transmitterIssuer, authorization, body)
                    : this.pushHandler.handle(authorization, body);
        }
        if (response.body() == null) {
            return ServerResponse.status(response.status()).build();
        }
        byte[] content = response.body().getBytes(StandardCharsets.UTF_8);
        return ServerResponse.status(response.status()).build((servletRequest, servletResponse) -> {
            servletResponse.setContentType(SsfPushResponse.CONTENT_TYPE);
            servletResponse.setHeader(HttpHeaders.CONTENT_LANGUAGE, SsfPushResponse.CONTENT_LANGUAGE);
            servletResponse.setContentLength(content.length);
            servletResponse.getOutputStream().write(content);
            return null;
        });
    }

}
