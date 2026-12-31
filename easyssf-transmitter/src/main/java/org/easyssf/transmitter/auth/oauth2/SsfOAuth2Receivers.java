package org.easyssf.transmitter.auth.oauth2;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUris;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.auth.oauth2.HttpSsfTokenIntrospector.ClientAuthentication;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverSettings;
import org.easyssf.transmitter.receiver.SsfReceiverSettings.Introspection;
import org.easyssf.transmitter.receiver.SsfReceiverSettingsException;
import org.easyssf.transmitter.receiver.SsfReceiverSettingsException.Setting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Puts together what knows the receivers of a configuration that are clients of other
 * authorization servers: an {@link IssuerSsfReceiverAuthenticator} for the ones whose
 * access tokens are JWTs and verified here, and an
 * {@link IntrospectionSsfReceiverAuthenticator} for the ones whose authorization server
 * is asked. What a configuration may not say is refused here, for every framework alike.
 */
public final class SsfOAuth2Receivers {

    private static final Logger logger = LoggerFactory.getLogger(SsfOAuth2Receivers.class);

    /** RFC 7518, section 3.2: the secret is the key of HS256 */
    private static final int MIN_SECRET_LENGTH_FOR_JWT = 32;

    private SsfOAuth2Receivers() {
    }

    /**
     * What knows the receivers that are clients of other authorization servers. The
     * receivers with a fixed token, and the clients of the authorization server the
     * application may be itself, are not looked at.
     * @param receivers the receivers of the configuration
     * @param settings what holds for all of them
     * @param registrations where receivers are registered
     * @param verifiers makes what verifies the access tokens of an issuer that are JWTs;
     * {@link SsfAccessTokenVerifierFactory#nimbus(SsfHttpClient)} for an integration that
     * has no JWT verification of its own
     * @param httpClient calls the introspection endpoints
     * @param dpopProofVerifier verifies DPoP proofs, {@code null} to refuse tokens that
     * are bound to a key
     * @return the authenticators, empty if no receiver is such a client
     * @throws SsfReceiverSettingsException if the issuer of a receiver is not known, two
     * receivers are the same client of an authorization server, a JWK Set URI is not
     * https or two receivers of an authorization server name different ones, the metadata
     * of an issuer without one is at no URL that may be called, a receiver is
     * introspected that is no client of another authorization server, an introspection
     * endpoint is not https, its client or secret is missing or too short, two receivers
     * of an authorization server name different ones, or more than one authorization
     * server is to be asked
     */
    public static List<SsfReceiverAuthenticator> authenticators(Collection<SsfReceiverSettings> receivers,
            SsfOAuth2Settings settings, SsfReceiverRegistrationStore registrations,
            SsfAccessTokenVerifierFactory verifiers, SsfHttpClient httpClient, SsfDpopProofVerifier dpopProofVerifier) {
        SsfAssert.notNull(receivers, "receivers must not be null");
        SsfAssert.notNull(settings, "settings must not be null");
        SsfAssert.notNull(registrations, "registrations must not be null");
        SsfAssert.notNull(verifiers, "verifiers must not be null");
        SsfAssert.notNull(httpClient, "httpClient must not be null");
        Map<IssuerSsfReceiverAuthenticator.Client, String> clients = new LinkedHashMap<>();
        Map<String, String> jwkSetUris = new LinkedHashMap<>();
        Map<String, Introspection> introspections = new LinkedHashMap<>();
        for (SsfReceiverSettings receiver : receivers) {
            if (!receiver.isClient() || !receiver.isClientOfAnotherAuthorizationServer()) {
                if (receiver.introspection().isPresent()) {
                    throw new SsfReceiverSettingsException(receiver.name(), Setting.INTROSPECTION,
                            "Only the access tokens of another authorization server are introspected: name the "
                                    + "authorization server the receiver is a client of");
                }
                continue;
            }
            String issuer = receiver.authorizationServer()
                .orElseThrow(() -> new SsfReceiverSettingsException(receiver.name(), Setting.ISSUER,
                        "The issuer of the access tokens of the receiver is not known"));
            // a client of another authorization server is named by its identifier there
            String clientId = receiver.clientId().orElse(receiver.name());
            if (clients.putIfAbsent(new IssuerSsfReceiverAuthenticator.Client(issuer, clientId),
                    receiver.name()) != null) {
                throw new SsfReceiverSettingsException(receiver.name(), Setting.CLIENT_ID,
                        "Another receiver is the client " + clientId + " of " + SsfUris.forMessage(issuer)
                                + " already");
            }
            if (receiver.jwkSetUri().isPresent()) {
                String jwkSetUri = receiver.jwkSetUri().get();
                // checked now and not with the first token, as an introspection endpoint
                // is
                if (!isAllowed(settings, jwkSetUri)) {
                    throw new SsfReceiverSettingsException(receiver.name(), Setting.JWK_SET_URI,
                            "The JWK Set URI has to be an https URL, or an http one of this machine or one that is "
                                    + "allowed for development");
                }
                String other = jwkSetUris.putIfAbsent(issuer, jwkSetUri);
                // one authorization server has its keys in one place
                if (other != null && !other.equals(jwkSetUri)) {
                    throw new SsfReceiverSettingsException(receiver.name(), Setting.JWK_SET_URI,
                            "Another receiver of " + SsfUris.forMessage(issuer)
                                    + " names another JWK Set URI for it: say it at one " + "of them");
                }
            }
            if (receiver.introspection().isPresent()) {
                Introspection introspection = checked(receiver, issuer, settings);
                Introspection other = introspections.putIfAbsent(issuer, introspection);
                // one authorization server is asked in one way
                if (other != null && !other.equals(introspection)) {
                    throw new SsfReceiverSettingsException(receiver.name(), Setting.INTROSPECTION_URI,
                            "Another receiver of " + SsfUris.forMessage(issuer)
                                    + " names another introspection endpoint or client "
                                    + "for it: say it at one of them");
                }
            }
        }
        if (introspections.size() > 1) {
            // an opaque token does not say whose it is: with two authorization servers
            // to ask, the token of the one would be shown to the other (RFC 7662, section
            // 4)
            throw new SsfReceiverSettingsException(null, Setting.INTROSPECTION,
                    "The access tokens of more than one authorization server are to be introspected: "
                            + introspections.keySet()
                                .stream()
                                .map(SsfUris::forMessage)
                                .collect(Collectors.joining(", "))
                            + ". An opaque token does not say which of "
                            + "them issued it and would be shown to all of them. Introspect at one, and have the "
                            + "others issue JWTs, or add an authenticator that knows which token goes where");
        }
        List<SsfReceiverAuthenticator> authenticators = new ArrayList<>();
        if (clients.isEmpty()) {
            return authenticators;
        }
        // the receivers of an issuer that is asked are all asked about
        Map<IssuerSsfReceiverAuthenticator.Client, String> verified = new LinkedHashMap<>();
        clients.forEach((client, name) -> {
            if (!introspections.containsKey(client.issuer())) {
                verified.put(client, name);
            }
        });
        // what is wrong with an issuer itself, which no setting for development would put
        // right: of every client, also one whose keys are named or whose tokens are
        // asked about, for which the metadata of the issuer is not read
        clients.forEach((client, name) -> {
            try {
                SsfAuthorizationServerMetadata.checkIssuer(client.issuer());
            }
            catch (IllegalArgumentException ex) {
                throw new SsfReceiverSettingsException(name, Setting.ISSUER, client.issuer(), ex.getMessage());
            }
        });
        verified.forEach((client, name) -> {
            // the metadata is read with the first token: where it may not be read at all
            // is said now, as it is of a JWK Set URI
            if (jwkSetUris.containsKey(client.issuer())) {
                return;
            }
            if (!SsfAuthorizationServerMetadata.mayBeRead(client.issuer(), settings)) {
                throw new SsfReceiverSettingsException(name, Setting.METADATA_URI, client.issuer(),
                        "The metadata of the issuer has to be at an https URL, or an http one of this machine or "
                                + "one that is allowed for development");
            }
        });
        if (!verified.isEmpty()) {
            IssuerSsfReceiverAuthenticator authenticator = new IssuerSsfReceiverAuthenticator(verified,
                    (issuer) -> verifiers.create(issuer, jwkSetUris.get(issuer)));
            configure(authenticator, settings, registrations, dpopProofVerifier);
            authenticator.setAudiences(settings.audiences());
            authenticator.setClientIdClaims(settings.clientIdClaims());
            authenticator.setClientTokenClaims(settings.clientTokenClaims());
            authenticators.add(authenticator);
        }
        introspections.forEach((issuer, introspection) -> {
            Map<String, String> introspected = new LinkedHashMap<>();
            clients.forEach((client, name) -> {
                if (client.issuer().equals(issuer)) {
                    introspected.put(client.clientId(), name);
                }
            });
            IntrospectionSsfReceiverAuthenticator authenticator = new IntrospectionSsfReceiverAuthenticator(issuer,
                    introspected,
                    HttpSsfTokenIntrospector
                        .builder(URI.create(introspection.uri()), introspection.clientId(),
                                introspection.clientSecret())
                        .authentication(introspection.authentication())
                        .audience(introspection.assertionAudience())
                        .httpClient(httpClient)
                        .build());
            configure(authenticator, settings, registrations, dpopProofVerifier);
            authenticator.setAudiences(settings.audiences());
            authenticator.setClientIdClaims(settings.clientIdClaims());
            authenticator.setClientTokenClaims(settings.clientTokenClaims());
            authenticator.setCacheDuration(settings.introspectionCacheDuration());
            authenticators.add(authenticator);
            logger.info("The access tokens of " + SsfUris.forMessage(issuer) + " are introspected at "
                    + SsfUris.forMessage(String.valueOf(introspection.uri())));
        });
        logger.info("SSF receivers that are clients of other authorization servers: " + clients.values());
        return authenticators;
    }

    private static void configure(AccessTokenSsfReceiverAuthenticator authenticator, SsfOAuth2Settings settings,
            SsfReceiverRegistrationStore registrations, SsfDpopProofVerifier dpopProofVerifier) {
        settings.applyTo(authenticator);
        authenticator.setReceiverRegistrations(registrations);
        if (dpopProofVerifier != null) {
            authenticator.setDpopProofVerifier(dpopProofVerifier);
        }
    }

    /**
     * @return whether the text is a URL the transmitter calls an authorization server at
     */
    private static boolean isAllowed(SsfOAuth2Settings settings, String url) {
        try {
            return url != null && settings.allowsUrl(URI.create(url));
        }
        catch (IllegalArgumentException ex) {
            return false;
        }
    }

    /**
     * RFC 7662, section 2.1: the endpoint is called by a client that authenticates, and
     * with TLS, as the token and the secret go there.
     * @return the introspection with what it leaves to its defaults
     */
    private static Introspection checked(SsfReceiverSettings receiver, String issuer, SsfOAuth2Settings settings) {
        Introspection introspection = receiver.introspection().orElseThrow();
        if (!isAllowed(settings, introspection.uri())) {
            throw new SsfReceiverSettingsException(receiver.name(), Setting.INTROSPECTION_URI,
                    "The introspection endpoint has to be an https URL, or an http one of this machine or one "
                            + "that is allowed for development");
        }
        if (introspection.clientId() == null || introspection.clientId().isBlank()) {
            throw new SsfReceiverSettingsException(receiver.name(), Setting.INTROSPECTION_CLIENT_ID,
                    "The client the transmitter calls the introspection endpoint as is not set");
        }
        if (introspection.clientSecret() == null || introspection.clientSecret().isBlank()) {
            throw new SsfReceiverSettingsException(receiver.name(), Setting.INTROSPECTION_CLIENT_SECRET,
                    "The secret of the client the transmitter calls the introspection endpoint as is not set");
        }
        ClientAuthentication authentication = (introspection.authentication() != null) ? introspection.authentication()
                : ClientAuthentication.CLIENT_SECRET_BASIC;
        if (authentication == ClientAuthentication.CLIENT_SECRET_JWT
                && introspection.clientSecret().getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_LENGTH_FOR_JWT) {
            throw new SsfReceiverSettingsException(receiver.name(), Setting.INTROSPECTION_CLIENT_SECRET,
                    "The secret of the client is too short to sign with: client_secret_jwt needs "
                            + MIN_SECRET_LENGTH_FOR_JWT + " bytes or more");
        }
        // RFC 7523, section 3 leaves open how the authorization server is named
        String assertionAudience = (introspection.assertionAudience() != null
                && !introspection.assertionAudience().isBlank()) ? introspection.assertionAudience() : issuer;
        return new Introspection(introspection.uri(), introspection.clientId(), introspection.clientSecret(),
                authentication, assertionAudience);
    }

}
