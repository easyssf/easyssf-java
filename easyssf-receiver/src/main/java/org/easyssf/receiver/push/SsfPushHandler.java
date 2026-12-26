package org.easyssf.receiver.push;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.SsfDeliveryProtocol;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.receiver.event.SsfEventHandlingException;
import org.easyssf.receiver.metrics.SsfReceiverMetrics;
import org.easyssf.receiver.set.SsfSetClaims;
import org.easyssf.receiver.set.SsfSetProcessor;
import org.easyssf.receiver.set.SsfSetVerificationException;
import org.easyssf.receiver.transmitter.SsfTransmitterUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.nimbusds.jose.util.JSONObjectUtils;

/**
 * Handles SETs delivered using HTTP push (RFC 8935), independent of the web framework:
 * call {@link #handle} from the endpoint the transmitter posts SETs to and send the
 * returned response.
 *
 * <p>
 * A SET is verified and handled before it is acknowledged with {@code 202 Accepted}.
 * Invalid SETs are rejected with {@code 400 Bad Request} and an error document. When the
 * SET could not be processed for a reason the transmitter is not responsible for (its
 * keys are temporarily not retrievable, an event handler failed) a {@code 5xx} status
 * asks it to deliver the SET again.
 *
 * <p>
 * One endpoint can serve all transmitters of a receiver, as the {@code iss} of a SET
 * tells its transmitter: {@link #handle(String, byte[])}. A receiver may as well give
 * every transmitter an endpoint of its own, a path with the name of the transmitter for
 * instance, and call {@link #handle(String, String, byte[])} with the issuer of the
 * transmitter the endpoint belongs to.
 */
public class SsfPushHandler {

    /**
     * The maximum size of a SET in bytes. An endpoint does not need to read more than one
     * byte beyond it.
     */
    public static final int MAX_SET_SIZE = 256 * 1024;

    private static final Logger logger = LoggerFactory.getLogger(SsfPushHandler.class);

    private static final String AUTHENTICATION_FAILED = "authentication_failed";

    private final SsfSetProcessor processor;

    private final Function<String, String> expectedAuthorizationHeaders;

    private final boolean headerDependsOnIssuer;

    private SsfReceiverMetrics metrics = SsfReceiverMetrics.NOOP;

    /**
     * @param processor processes the received SETs
     * @param expectedAuthorizationHeader the exact {@code Authorization} header the
     * transmitter must send, {@code null} to not check the header
     */
    public SsfPushHandler(SsfSetProcessor processor, String expectedAuthorizationHeader) {
        SsfAssert.notNull(processor, "processor must not be null");
        this.processor = processor;
        this.expectedAuthorizationHeaders = (issuer) -> expectedAuthorizationHeader;
        this.headerDependsOnIssuer = false;
    }

    /**
     * For a receiver with several transmitters: the {@code Authorization} header a
     * transmitter has to send is looked up by the issuer of the SET, which is read before
     * the SET is verified.
     * @param processor processes the SETs
     * @param expectedAuthorizationHeaders the exact {@code Authorization} header the
     * transmitter with an issuer has to send, {@code null} if none is expected from it
     */
    public SsfPushHandler(SsfSetProcessor processor, Function<String, String> expectedAuthorizationHeaders) {
        SsfAssert.notNull(processor, "processor must not be null");
        SsfAssert.notNull(expectedAuthorizationHeaders, "expectedAuthorizationHeaders must not be null");
        this.processor = processor;
        this.expectedAuthorizationHeaders = expectedAuthorizationHeaders;
        this.headerDependsOnIssuer = true;
    }

    public void setMetrics(SsfReceiverMetrics metrics) {
        SsfAssert.notNull(metrics, "metrics must not be null");
        this.metrics = metrics;
    }

    /**
     * Checks the {@code Authorization} header of a push request before its body is read,
     * so that a caller that is not the transmitter cannot make the endpoint read a body
     * of up to {@link #MAX_SET_SIZE}. Optional: {@link #handle} checks the header as
     * well.
     * @param authorizationHeader the {@code Authorization} header of the request, may be
     * {@code null}
     * @return the response to send without reading the body, or {@code null} if the body
     * is to be read and passed to {@link #handle}: the header is the expected one, none
     * is expected, or the expected one depends on the issuer of the SET
     */
    public SsfPushResponse authenticate(String authorizationHeader) {
        if (!this.headerDependsOnIssuer && !isAuthenticated(authorizationHeader, null)) {
            this.metrics.setReceived(SsfDeliveryMethod.PUSH, SsfReceiverMetrics.SetOutcome.UNAUTHENTICATED);
            return error(401, AUTHENTICATION_FAILED, "The transmitter could not be authenticated");
        }
        return null;
    }

    /**
     * Handles a push request.
     * @param authorizationHeader the {@code Authorization} header of the request, may be
     * {@code null}
     * @param body the body of the request, the SET in JWS compact serialization
     * @return the response to send to the transmitter
     */
    public SsfPushResponse handle(String authorizationHeader, byte[] body) {
        SsfPushResponse unauthenticated = authenticate(authorizationHeader);
        if (unauthenticated != null) {
            return unauthenticated;
        }
        if (body == null || body.length > MAX_SET_SIZE) {
            return error(413, SsfSetVerificationException.INVALID_REQUEST, "The SET is too large");
        }
        String encodedSet = new String(body, StandardCharsets.UTF_8).strip();
        if (this.headerDependsOnIssuer) {
            String issuer = SsfSetClaims.unverifiedIssuer(encodedSet);
            if (!isAuthenticated(authorizationHeader, issuer)) {
                this.metrics.setReceived(issuer, SsfDeliveryMethod.PUSH, SsfReceiverMetrics.SetOutcome.UNAUTHENTICATED);
                return error(401, AUTHENTICATION_FAILED, "The transmitter could not be authenticated");
            }
        }
        return process(encodedSet);
    }

    private SsfPushResponse process(String encodedSet) {
        try {
            this.processor.process(encodedSet, SsfDeliveryMethod.PUSH);
        }
        catch (SsfSetVerificationException ex) {
            logger.debug("Rejecting SET: " + ex.getMessage(), ex);
            return error(400, ex.getErrorCode(), ex.getMessage());
        }
        catch (SsfTransmitterUnavailableException ex) {
            logger.warn("Could not verify SET, asking the transmitter to deliver it again: " + ex.getMessage());
            logger.debug("Cause of the failed SET verification", ex);
            return new SsfPushResponse(503, null);
        }
        catch (SsfEventHandlingException ex) {
            // already logged per handler
            return new SsfPushResponse(500, null);
        }
        return new SsfPushResponse(202, null);
    }

    /**
     * Checks the {@code Authorization} header of a push request to the endpoint of one
     * transmitter, before its body is read. An endpoint per transmitter, at a path of its
     * own for instance, knows the transmitter without reading the SET, so the header is
     * checked first also where the receiver has several transmitters.
     * @param transmitterIssuer the issuer of the transmitter the endpoint belongs to
     * @param authorizationHeader the {@code Authorization} header of the request, may be
     * {@code null}
     * @return the response to send without reading the body, or {@code null} if the body
     * is to be read and passed to {@link #handle(String, String, byte[])}
     */
    public SsfPushResponse authenticate(String transmitterIssuer, String authorizationHeader) {
        SsfAssert.hasText(transmitterIssuer, "transmitterIssuer must not be empty");
        if (!isAuthenticated(authorizationHeader, transmitterIssuer)) {
            this.metrics.setReceived(transmitterIssuer, SsfDeliveryMethod.PUSH,
                    SsfReceiverMetrics.SetOutcome.UNAUTHENTICATED);
            return error(401, AUTHENTICATION_FAILED, "The transmitter could not be authenticated");
        }
        return null;
    }

    /**
     * Handles a push request to the endpoint of one transmitter: the header is the one of
     * that transmitter, and the SET has to be one of that transmitter. A SET with the
     * {@code iss} of another transmitter of the receiver is rejected as
     * {@code invalid_issuer} although the receiver could verify it: it came to the wrong
     * endpoint, with the header of another transmitter.
     * @param transmitterIssuer the issuer of the transmitter the endpoint belongs to
     * @param authorizationHeader the {@code Authorization} header of the request, may be
     * {@code null}
     * @param body the body of the request, the SET in JWS compact serialization
     * @return the response to send to the transmitter
     */
    public SsfPushResponse handle(String transmitterIssuer, String authorizationHeader, byte[] body) {
        SsfPushResponse unauthenticated = authenticate(transmitterIssuer, authorizationHeader);
        if (unauthenticated != null) {
            return unauthenticated;
        }
        if (body == null || body.length > MAX_SET_SIZE) {
            return error(413, SsfSetVerificationException.INVALID_REQUEST, "The SET is too large");
        }
        String encodedSet = new String(body, StandardCharsets.UTF_8).strip();
        String issuer = SsfSetClaims.unverifiedIssuer(encodedSet);
        if (issuer == null) {
            // RFC 8417 requires iss: not a SET
            this.metrics.setReceived(transmitterIssuer, SsfDeliveryMethod.PUSH, SsfReceiverMetrics.SetOutcome.INVALID);
            return error(400, SsfSetVerificationException.INVALID_REQUEST, "The SET cannot be parsed or has no issuer");
        }
        if (!transmitterIssuer.equals(issuer)) {
            logger.debug("Rejecting SET of '" + issuer + "' at the endpoint of " + transmitterIssuer);
            this.metrics.setReceived(transmitterIssuer, SsfDeliveryMethod.PUSH, SsfReceiverMetrics.SetOutcome.INVALID);
            return error(400, SsfSetVerificationException.INVALID_ISSUER,
                    "The SET was not issued by the transmitter of this endpoint");
        }
        return process(encodedSet);
    }

    private boolean isAuthenticated(String authorizationHeader, String issuer) {
        String expected = this.expectedAuthorizationHeaders.apply(issuer);
        if (expected == null) {
            return true;
        }
        return authorizationHeader != null && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                authorizationHeader.getBytes(StandardCharsets.UTF_8));
    }

    private static SsfPushResponse error(int status, String errorCode, String description) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put(SsfDeliveryProtocol.ERR, errorCode);
        if (description != null) {
            error.put(SsfDeliveryProtocol.DESCRIPTION, description);
        }
        return new SsfPushResponse(status, JSONObjectUtils.toJSONString(error));
    }

}
