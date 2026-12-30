package org.easyssf.transmitter.receiver;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUris;
import org.easyssf.transmitter.auth.FixedTokenSsfReceiverAuthenticator;
import org.easyssf.transmitter.auth.SsfReceiverAccess;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.auth.oauth2.HttpSsfTokenIntrospector;
import org.easyssf.transmitter.receiver.SsfReceiverSettingsException.Setting;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;

/**
 * A receiver as the configuration of an application names it: what is
 * {@linkplain SsfReceiverRegistration registered} of it, and how it is known when it
 * calls. An integration with a framework reads these from its configuration and has them
 * {@linkplain #register registered} and {@linkplain #fixedTokenAuthenticators
 * authenticated} here, so that the rules are the same whatever the framework.
 *
 * <p>
 * A receiver is known in one of three ways:
 * <ul>
 * <li>by a <b>fixed access token</b>;</li>
 * <li>as a <b>client of the authorization server the application is</b>: it has no token
 * here, and its client identifier is its name unless another is given;</li>
 * <li>as a <b>client of another authorization server</b>: its client identifier is unique
 * there only, so its registration is not found by it.</li>
 * </ul>
 */
public final class SsfReceiverSettings {

    private final SsfReceiverRegistration registration;

    private final String accessToken;

    private final String clientId;

    private final boolean clientOfAnotherAuthorizationServer;

    private final String authorizationServer;

    private final String jwkSetUri;

    private final Introspection introspection;

    private SsfReceiverSettings(Builder builder) {
        this.registration = builder.registration;
        this.accessToken = builder.accessToken;
        this.clientId = builder.clientId;
        this.clientOfAnotherAuthorizationServer = builder.clientOfAnotherAuthorizationServer
                || builder.authorizationServer != null;
        this.authorizationServer = builder.authorizationServer;
        this.jwkSetUri = builder.jwkSetUri;
        this.introspection = builder.introspection;
    }

    /**
     * @param registration what is registered of the receiver, with its name and without
     * its client, which {@link #registration()} adds
     */
    public static Builder builder(SsfReceiverRegistration registration) {
        SsfAssert.notNull(registration, "registration must not be null");
        return new Builder(registration);
    }

    public String name() {
        return this.registration.name();
    }

    /**
     * @return the fixed access token the receiver calls with, empty for a client of an
     * authorization server
     */
    public Optional<String> accessToken() {
        return Optional.ofNullable(this.accessToken);
    }

    /**
     * @return the client identifier that was given, empty if none was
     */
    public Optional<String> clientId() {
        return Optional.ofNullable(this.clientId);
    }

    /**
     * @return whether the receiver is a client of an authorization server and not one
     * with a fixed token
     */
    public boolean isClient() {
        return this.accessToken == null;
    }

    /**
     * @return whether the receiver is a client of another authorization server than the
     * one the application may be
     */
    public boolean isClientOfAnotherAuthorizationServer() {
        return this.clientOfAnotherAuthorizationServer;
    }

    /**
     * @return the issuer of the other authorization server the receiver is a client of,
     * the {@code iss} of its access tokens; empty if it is none or the issuer is not
     * known
     */
    public Optional<String> authorizationServer() {
        return Optional.ofNullable(this.authorizationServer);
    }

    /**
     * @return where the keys of that authorization server are; empty to find them through
     * its metadata
     */
    public Optional<String> jwkSetUri() {
        return Optional.ofNullable(this.jwkSetUri);
    }

    /**
     * @return how that authorization server is asked about the access tokens of the
     * receiver (RFC 7662); empty for access tokens that are JWTs and verified here
     */
    public Optional<Introspection> introspection() {
        return Optional.ofNullable(this.introspection);
    }

    /**
     * The registration of the receiver as it is stored. A client of the authorization
     * server the application is has its client in it, by which its registration is found
     * when it calls: the identifier that was given, or its name. A client of another
     * authorization server has none, as a client identifier is unique at its
     * authorization server only.
     */
    public SsfReceiverRegistration registration() {
        if (isClient() && !this.clientOfAnotherAuthorizationServer) {
            return this.registration.toBuilder().clientId((this.clientId != null) ? this.clientId : name()).build();
        }
        return this.registration;
    }

    /**
     * Registers the receivers of a configuration for a transmitter.
     * @param store where receivers are registered
     * @param transmitter the settings of the transmitter they are receivers of
     * @throws SsfReceiverSettingsException if a receiver has no access, has a token and
     * is a client as well, speaks a profile the transmitter does not, or is the client
     * another receiver of the transmitter is already
     */
    public static void register(SsfReceiverRegistrationStore store, SsfTransmitterSettings transmitter,
            Collection<SsfReceiverSettings> receivers) {
        SsfAssert.notNull(store, "store must not be null");
        SsfAssert.notNull(transmitter, "transmitter must not be null");
        SsfAssert.notNull(receivers, "receivers must not be null");
        validate(transmitter, receivers);
        for (SsfReceiverSettings receiver : receivers) {
            SsfReceiverRegistration registration = receiver.registration();
            try {
                store.save(transmitter.issuer(), registration);
            }
            catch (IllegalArgumentException ex) {
                throw new SsfReceiverSettingsException(receiver.name(), Setting.CLIENT_ID, ex.getMessage());
            }
        }
    }

    /**
     * Checks the receivers of a configuration against the transmitter they are receivers
     * of, without registering them: for an application that keeps its receivers in a
     * store of its own, where {@link #register} is not called.
     * @throws SsfReceiverSettingsException if a receiver has no access, has a token and
     * is a client as well, or speaks a profile the transmitter does not
     */
    public static void validate(SsfTransmitterSettings transmitter, Collection<SsfReceiverSettings> receivers) {
        SsfAssert.notNull(transmitter, "transmitter must not be null");
        SsfAssert.notNull(receivers, "receivers must not be null");
        for (SsfReceiverSettings receiver : receivers) {
            receiver.check();
            if (!transmitter.profiles().contains(receiver.registration.profile())) {
                throw new SsfReceiverSettingsException(receiver.name(), Setting.PROFILE,
                        "The transmitter does not speak the profile " + receiver.registration.profile()
                                + " of the receiver, it speaks " + transmitter.profiles());
            }
        }
    }

    /**
     * What knows the receivers of a configuration that call with a fixed access token,
     * one for each of them. The other receivers are clients of an authorization server
     * and known by what knows its access tokens.
     * @param clientsAreKnown whether something knows a receiver by its client that is no
     * client of another authorization server: the authorization server the application is
     * itself, or an authenticator the application adds
     * @throws SsfReceiverSettingsException if a receiver has no access, has a token and
     * is a client as well, or has no token and nothing that knows it by its client
     */
    public static List<SsfReceiverAuthenticator> fixedTokenAuthenticators(Collection<SsfReceiverSettings> receivers,
            boolean clientsAreKnown) {
        SsfAssert.notNull(receivers, "receivers must not be null");
        List<SsfReceiverAuthenticator> authenticators = new ArrayList<>();
        for (SsfReceiverSettings receiver : receivers) {
            receiver.check();
            if (receiver.isClient()) {
                if (!clientsAreKnown && !receiver.clientOfAnotherAuthorizationServer) {
                    throw new SsfReceiverSettingsException(receiver.name(), Setting.ACCESS_TOKEN,
                            "The receiver needs an access token, or something that knows it by its client: the "
                                    + "authorization server whose client it is, or an authenticator of the "
                                    + "application");
                }
                continue;
            }
            authenticators.add(new FixedTokenSsfReceiverAuthenticator(receiver.name(), receiver.accessToken,
                    receiver.registration.access()));
        }
        return authenticators;
    }

    /**
     * What a receiver has to be like whoever knows it, checked where it is registered and
     * where it is authenticated: an application that authenticates its receivers itself
     * registers them all the same.
     */
    private void check() {
        if (this.registration.access() == SsfReceiverAccess.NONE) {
            throw new SsfReceiverSettingsException(name(), Setting.ACCESS,
                    "The access of a receiver is 'read' or 'manage'");
        }
        if (!isClient() && (this.clientId != null || this.clientOfAnotherAuthorizationServer)) {
            throw new SsfReceiverSettingsException(name(), Setting.ACCESS_TOKEN,
                    "A receiver has an access token or is a client of an authorization server, not both");
        }
    }

    /**
     * Without the access token, which is a secret.
     */
    @Override
    public String toString() {
        return "SsfReceiverSettings[name=" + name() + ", accessToken="
                + ((this.accessToken != null) ? "(set)" : "(none)") + ", clientId=" + this.clientId
                + ", clientOfAnotherAuthorizationServer=" + this.clientOfAnotherAuthorizationServer + "]";
    }

    /**
     * How the introspection endpoint of an authorization server is called (RFC 7662,
     * section 2.1): by a client that authenticates.
     *
     * @param uri the introspection endpoint
     * @param clientId the client the transmitter calls it as
     * @param clientSecret the secret of that client
     * @param authentication how the client authenticates, {@code null} for
     * {@code client_secret_basic}
     * @param assertionAudience the audience of the assertion of
     * {@code client_secret_jwt}, {@code null} for the issuer of the authorization server
     */
    public record Introspection(
            String uri,
            String clientId,
            String clientSecret,
            HttpSsfTokenIntrospector.ClientAuthentication authentication,
            String assertionAudience
    ) {

        /**
         * Without the secret.
         */
        @Override
        public String toString() {
            return "Introspection[uri=" + SsfUris.forMessage(String.valueOf(this.uri)) + ", clientId=" + this.clientId
                    + ", authentication=" + this.authentication + "]";
        }

    }

    /**
     * Builds the {@link SsfReceiverSettings} of one receiver.
     */
    public static final class Builder {

        private final SsfReceiverRegistration registration;

        private String accessToken;

        private String clientId;

        private boolean clientOfAnotherAuthorizationServer;

        private String authorizationServer;

        private String jwkSetUri;

        private Introspection introspection;

        private Builder(SsfReceiverRegistration registration) {
            this.registration = registration;
        }

        /**
         * @param accessToken the fixed access token the receiver calls with; {@code null}
         * or blank for a client of an authorization server
         */
        public Builder accessToken(String accessToken) {
            this.accessToken = (accessToken != null && !accessToken.isBlank()) ? accessToken : null;
            return this;
        }

        /**
         * @param clientId the identifier of the client the receiver is; {@code null} or
         * blank for its name
         */
        public Builder clientId(String clientId) {
            this.clientId = (clientId != null && !clientId.isBlank()) ? clientId : null;
            return this;
        }

        /**
         * @param clientOfAnotherAuthorizationServer whether the receiver is a client of
         * another authorization server than the one the application may be
         */
        public Builder clientOfAnotherAuthorizationServer(boolean clientOfAnotherAuthorizationServer) {
            this.clientOfAnotherAuthorizationServer = clientOfAnotherAuthorizationServer;
            return this;
        }

        /**
         * @param issuer the issuer of the other authorization server the receiver is a
         * client of, which makes it a client of another authorization server;
         * {@code null} or blank for none
         */
        public Builder authorizationServer(String issuer) {
            this.authorizationServer = (issuer != null && !issuer.isBlank()) ? issuer : null;
            return this;
        }

        /**
         * @param jwkSetUri where the keys of that authorization server are; {@code null}
         * or blank to find them through its metadata
         */
        public Builder jwkSetUri(String jwkSetUri) {
            this.jwkSetUri = (jwkSetUri != null && !jwkSetUri.isBlank()) ? jwkSetUri : null;
            return this;
        }

        /**
         * @param introspection how that authorization server is asked about the access
         * tokens of the receiver; {@code null} for access tokens that are verified here
         */
        public Builder introspection(Introspection introspection) {
            this.introspection = introspection;
            return this;
        }

        public SsfReceiverSettings build() {
            return new SsfReceiverSettings(this);
        }

    }

}
