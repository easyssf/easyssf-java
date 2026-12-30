package org.easyssf.transmitter.stream;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;

/**
 * Says whether a transmitter is willing to push to the {@code endpoint_url} a receiver
 * names for its stream (RFC 8935, section 2). The receiver chooses that URL and the
 * transmitter calls it, from where the transmitter runs: without a rule a receiver can
 * make it call whatever it can reach.
 *
 * <p>
 * It is asked when a stream is created and when its delivery is changed, with the
 * receiver that asks and what the transmitter knows of it, so it should answer quickly
 * and not fail. {@link #standard()} is the rule of the library; an application adds to it
 * with {@link #and(SsfPushEndpointPolicy)} or replaces it: to allow the hosts of its
 * customers only, to look a receiver up somewhere, or to refuse addresses inside its own
 * network, for which there is {@link #publicAddressesOnly()}.
 *
 * <p>
 * It is asked again right before every push, on the thread that pushes: a host name may
 * lead somewhere else than it did when the stream was created, and the rules may have
 * changed. A SET for an endpoint that is refused then is given up, where whoever operates
 * the transmitter finds it.
 */
@FunctionalInterface
public interface SsfPushEndpointPolicy {

    /**
     * What a push endpoint is checked for.
     *
     * @param settings the settings of the transmitter
     * @param receiver the name of the receiver that asks
     * @param registration what the transmitter knows of the receiver, empty for one that
     * is not registered
     */
    record Context(
            SsfTransmitterSettings settings,
            String receiver,
            Optional<SsfReceiverRegistration> registration
    ) {

        public Context {
            SsfAssert.notNull(settings, "settings must not be null");
            SsfAssert.hasText(receiver, "receiver must not be empty");
            registration = (registration != null) ? registration : Optional.empty();
        }

    }

    /**
     * @param endpointUrl the push endpoint a stream asks for: an absolute URL with a host
     * and without a fragment, which is checked before
     * @param context who asks
     * @return empty if the transmitter pushes there; otherwise why not, which the
     * receiver is told with {@code invalid_request}, so it should give nothing away
     */
    Optional<String> refusal(URI endpointUrl, Context context);

    /**
     * @param next what is asked if this allows the endpoint
     * @return a policy that allows what both allow, and refuses with the reason of the
     * first that refuses
     */
    default SsfPushEndpointPolicy and(SsfPushEndpointPolicy next) {
        SsfAssert.notNull(next, "next must not be null");
        return (endpointUrl, context) -> {
            Optional<String> refusal = refusal(endpointUrl, context);
            return refusal.isPresent() ? refusal : next.refusal(endpointUrl, context);
        };
    }

    /**
     * A rule that keeps the transmitter from calling into its own network: it refuses an
     * endpoint whose host is, or leads to, an address that is not a public one. Not part
     * of {@link #standard()}, as a transmitter may well push to receivers next to it; an
     * application adds it with {@code standard().and(publicAddressesOnly())}.
     *
     * <p>
     * Refused are the loopback addresses, the private ones (RFC 1918, and the unique
     * local addresses of IPv6, RFC 4193), the link-local ones (RFC 3927 and RFC 4291,
     * where the metadata services of cloud providers are), the shared address space of
     * RFC 6598, "this network" (RFC 1122, section 3.2.1.3), the unspecified address and
     * multicast addresses. A host with several addresses is refused if one of them is.
     *
     * <p>
     * A host that cannot be looked up is not refused: there is nothing to call, and the
     * push fails by itself. The transmitter asks again before every push, so a name that
     * leads elsewhere later is refused then. What is left open is a name that changes
     * between that look and the connection, which looks the name up once more.
     */
    static SsfPushEndpointPolicy publicAddressesOnly() {
        return publicAddressesOnly((host) -> {
            try {
                return List.of(InetAddress.getAllByName(host));
            }
            catch (UnknownHostException ex) {
                return List.of();
            }
        });
    }

    /**
     * {@link #publicAddressesOnly()} with a look-up of the application.
     * @param resolver the addresses of a host, empty if it has none
     */
    static SsfPushEndpointPolicy publicAddressesOnly(Function<String, List<InetAddress>> resolver) {
        SsfAssert.notNull(resolver, "resolver must not be null");
        return (endpointUrl, context) -> {
            String host = endpointUrl.getHost();
            // an IPv6 address is in brackets in a URL
            if (host.startsWith("[") && host.endsWith("]")) {
                host = host.substring(1, host.length() - 1);
            }
            for (InetAddress address : resolver.apply(host)) {
                if (!isPublic(address)) {
                    return Optional.of("delivery.endpoint_url must not lead into a private network");
                }
            }
            return Optional.empty();
        };
    }

    private static boolean isPublic(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        int first = bytes[0] & 0xff;
        if (bytes.length == 4) {
            // 0.0.0.0/8 is "this network", 100.64.0.0/10 the shared address space
            return first != 0 && !(first == 100 && (bytes[1] & 0xc0) == 64);
        }
        // fc00::/7, the unique local addresses
        return (first & 0xfe) != 0xfc;
    }

    /**
     * The rule of the library: nothing but https (RFC 8935, section 5.1), unless the
     * settings name http URLs the transmitter pushes to
     * ({@link SsfTransmitterSettings#allowsPushEndpoint(URI)}), and of those URLs the
     * ones the registration of the receiver allows
     * ({@link SsfReceiverRegistration#allowsPushEndpoint(URI)}), which is every one if it
     * names none.
     */
    static SsfPushEndpointPolicy standard() {
        return (endpointUrl, context) -> {
            if (endpointUrl.getRawUserInfo() != null) {
                // nothing of SSF needs it, RFC 9110, section 4.2.4 deprecates it, and a
                // password in a URL ends up where URLs do: in the stream that is stored,
                // and in a log
                return Optional.of("delivery.endpoint_url must not have user information");
            }
            if (!context.settings().allowsPushEndpoint(endpointUrl)) {
                return Optional.of("delivery.endpoint_url must be an https URL");
            }
            // of all the places it could push to, the ones this receiver may name
            if (!context.registration().map((known) -> known.allowsPushEndpoint(endpointUrl)).orElse(true)) {
                return Optional.of("delivery.endpoint_url is not one this receiver may use");
            }
            return Optional.empty();
        };
    }

}
