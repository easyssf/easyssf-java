package org.easyssf.core.stream;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfCollections;

/**
 * How the SETs of a stream are delivered: the {@code delivery} member of a stream
 * configuration (SSF 1.0, sections 6.1 and 8.1.1).
 *
 * @param method the identifier of the delivery method, see
 * {@link SsfDeliveryMethod#uri()}; a transmitter may offer one this library does not know
 * @param endpointUrl the push endpoint of the receiver, set by the receiver, or the poll
 * endpoint of the transmitter, set by the transmitter; {@code null} if not known
 * @param authorizationHeader the {@code Authorization} header the transmitter sends with
 * every push (SSF 1.0, section 6.1.1), a secret; {@code null} if the receiver asks for
 * none or the transmitter does not return it
 * @param additionalProperties members of the delivery this library does not know, which a
 * transmitter defines for itself, by their names; sent as they are, see
 * {@link #withProperty(String, Object)}. A member whose value is {@code null} is left out
 */
public record SsfStreamDelivery(
        String method,
        URI endpointUrl,
        String authorizationHeader,
        Map<String, Object> additionalProperties
) {

    private static final Set<String> KNOWN_PROPERTIES = Set.of("method", "endpoint_url", "authorization_header");

    public SsfStreamDelivery {
        SsfAssert.hasText(method, "method must not be empty");
        // a member that is null is one that is not there, as for a stream request: the
        // specification gives JSON null no meaning, and withProperty takes a member
        // out with it
        Map<String, Object> members = new LinkedHashMap<>(
                (additionalProperties != null) ? additionalProperties : Map.of());
        members.values().removeIf(Objects::isNull);
        additionalProperties = SsfCollections.copyOf(members);
        for (String name : additionalProperties.keySet()) {
            SsfAssert.isTrue(name != null && !name.isBlank() && !KNOWN_PROPERTIES.contains(name),
                    "'" + name + "' is no additional property of a delivery");
        }
    }

    /**
     * A delivery with the members the specification defines.
     */
    public SsfStreamDelivery(String method, URI endpointUrl, String authorizationHeader) {
        this(method, endpointUrl, authorizationHeader, Map.of());
    }

    /**
     * The receiver polls (RFC 8936); the transmitter supplies the endpoint.
     */
    public static SsfStreamDelivery poll() {
        return new SsfStreamDelivery(SsfDeliveryMethod.POLL.uri(), null, null);
    }

    /**
     * The transmitter pushes (RFC 8935) to an endpoint of the receiver.
     * @param endpointUrl the push endpoint of the receiver, as the transmitter reaches it
     */
    public static SsfStreamDelivery push(URI endpointUrl) {
        SsfAssert.notNull(endpointUrl, "endpointUrl must not be null");
        // a push is authorized with the authorization_header of the stream (SSF 1.0,
        // section 6.1.1), not with a password in the URL, which RFC 9110, section 4.2.4
        // deprecates and which ends up wherever the URL of a stream does
        SsfAssert.isTrue(endpointUrl.getRawUserInfo() == null, "endpointUrl must not have user information");
        return new SsfStreamDelivery(SsfDeliveryMethod.PUSH.uri(), endpointUrl, null);
    }

    /**
     * Reads a {@code delivery} member a peer sent, leniently.
     * @param delivery the value of the member, may be {@code null}
     * @return the delivery, {@code null} if the value is not an object with a
     * {@code method}; an {@code endpoint_url} that is not a URI is left out
     */
    public static SsfStreamDelivery from(Object delivery) {
        if (!(delivery instanceof Map<?, ?> claims) || !(claims.get("method") instanceof String method)
                || method.isBlank()) {
            return null;
        }
        URI endpointUrl = null;
        if (claims.get("endpoint_url") instanceof String value && !value.isBlank()) {
            try {
                endpointUrl = new URI(value);
            }
            catch (URISyntaxException ex) {
                // left out
            }
        }
        return new SsfStreamDelivery(method, endpointUrl,
                (claims.get("authorization_header") instanceof String header) ? header : null);
    }

    /**
     * Reads the {@code delivery} member of a request of a receiver, strictly.
     * @param delivery the value of the member
     * @throws SsfStreamRequestException if it is not an object, has no {@code method}, an
     * {@code endpoint_url} that is not an absolute URL or has user information, none
     * although the transmitter is to push, or an {@code authorization_header} that is not
     * a string
     */
    public static SsfStreamDelivery parse(Object delivery) {
        if (!(delivery instanceof Map<?, ?> claims)) {
            throw new SsfStreamRequestException("delivery", "must be an object");
        }
        if (!(claims.get("method") instanceof String method) || method.isBlank()) {
            throw new SsfStreamRequestException("delivery.method", "is required");
        }
        URI endpointUrl = null;
        Object url = claims.get("endpoint_url");
        if (url != null) {
            try {
                endpointUrl = (url instanceof String value) ? new URI(value) : null;
            }
            catch (URISyntaxException ex) {
                // refused below
            }
            if (endpointUrl == null || !endpointUrl.isAbsolute() || endpointUrl.getHost() == null) {
                throw new SsfStreamRequestException("delivery.endpoint_url", "must be an absolute URL");
            }
            if (endpointUrl.getRawUserInfo() != null) {
                // the authorization_header is what a push is authorized with
                throw new SsfStreamRequestException("delivery.endpoint_url", "must not have user information");
            }
        }
        // by either name of the method: the one of SSF 1.0 and the one the drafts had
        else if (SsfDeliveryMethod.fromUri(method) == SsfDeliveryMethod.PUSH) {
            throw new SsfStreamRequestException("delivery.endpoint_url", "is required for push delivery");
        }
        Object header = claims.get("authorization_header");
        if (header != null && !(header instanceof String)) {
            throw new SsfStreamRequestException("delivery.authorization_header", "must be a string");
        }
        return new SsfStreamDelivery(method, endpointUrl, (String) header);
    }

    /**
     * @param endpointUrl the endpoint, {@code null} for none; without user information,
     * as with {@link #push(URI)}
     */
    public SsfStreamDelivery withEndpointUrl(URI endpointUrl) {
        SsfAssert.isTrue(endpointUrl == null || endpointUrl.getRawUserInfo() == null,
                "endpointUrl must not have user information");
        return new SsfStreamDelivery(this.method, endpointUrl, this.authorizationHeader, this.additionalProperties);
    }

    /**
     * @param authorizationHeader the {@code Authorization} header the transmitter has to
     * send, {@code null} for none
     */
    public SsfStreamDelivery withAuthorizationHeader(String authorizationHeader) {
        return new SsfStreamDelivery(this.method, this.endpointUrl, authorizationHeader, this.additionalProperties);
    }

    /**
     * This delivery with a member the specification does not define, an option of the
     * delivery a transmitter offers for itself. It is sent as it is; what a peer sent is
     * read without such members, see {@link #from(Object)}.
     * @param name the name of the member, none of the ones the specification defines
     * @param value its value as JSON has it: a string, a number, a boolean, a list or a
     * map of these; {@code null} to take the member out
     */
    public SsfStreamDelivery withProperty(String name, Object value) {
        SsfAssert.hasText(name, "name must not be empty");
        Map<String, Object> members = new LinkedHashMap<>(this.additionalProperties);
        if (value != null) {
            members.put(name, value);
        }
        else {
            members.remove(name);
        }
        return new SsfStreamDelivery(this.method, this.endpointUrl, this.authorizationHeader, members);
    }

    /**
     * The delivery as a transmitter that keeps the header to itself returns it.
     */
    public SsfStreamDelivery withoutAuthorizationHeader() {
        return withAuthorizationHeader(null);
    }

    /**
     * @return the delivery method, {@code null} if it is not one this library knows
     */
    public SsfDeliveryMethod deliveryMethod() {
        return SsfDeliveryMethod.fromUri(this.method);
    }

    public boolean isPush() {
        return deliveryMethod() == SsfDeliveryMethod.PUSH;
    }

    public boolean isPoll() {
        return deliveryMethod() == SsfDeliveryMethod.POLL;
    }

    /**
     * @return whether the method is named as the drafts before SSF 1.0 named it, see
     * {@link SsfDeliveryMethod#legacyUri()}
     */
    public boolean hasLegacyMethod() {
        SsfDeliveryMethod deliveryMethod = deliveryMethod();
        return deliveryMethod != null && deliveryMethod.legacyUri().equals(this.method);
    }

    /**
     * Whether the SETs go the same way: by the same method and, pushed, to the same
     * endpoint. The poll endpoint is the transmitter's to choose and not compared, nor is
     * the {@code Authorization} header.
     */
    public boolean hasSameTargetAs(SsfStreamDelivery other) {
        if (other == null || !this.method.equals(other.method)) {
            return false;
        }
        return isPoll() || Objects.equals(this.endpointUrl, other.endpointUrl);
    }

    /**
     * The {@code delivery} member as it is sent.
     */
    public Map<String, Object> claims() {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("method", this.method);
        if (this.endpointUrl != null) {
            claims.put("endpoint_url", this.endpointUrl.toString());
        }
        if (this.authorizationHeader != null) {
            claims.put("authorization_header", this.authorizationHeader);
        }
        claims.putAll(this.additionalProperties);
        return claims;
    }

    /**
     * Without the {@code Authorization} header, which is a secret, and with the names of
     * the additional members only, which may be secrets too.
     */
    @Override
    public String toString() {
        return "SsfStreamDelivery[method=" + this.method + ", endpointUrl=" + this.endpointUrl
                + ", authorizationHeader=" + ((this.authorizationHeader != null) ? "(set)" : "(none)")
                + ", additionalProperties=" + this.additionalProperties.keySet() + "]";
    }

}
