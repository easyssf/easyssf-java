package org.easyssf.transmitter;

import java.net.URI;
import java.text.ParseException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.event.SsfSubject;
import org.easyssf.core.event.SsfSubjectIdentifiers;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.http.SsfEndpointRequest;
import org.easyssf.transmitter.http.SsfEndpointResponse;
import org.easyssf.transmitter.http.SsfTransmitterEndpoints;
import org.easyssf.transmitter.outbox.InMemorySsfOutboxStore;
import org.easyssf.transmitter.registry.InMemorySsfTransmitterRegistry;
import org.easyssf.transmitter.registry.SsfTransmitterRegistrar;
import org.easyssf.transmitter.registry.SsfTransmitterResolver;
import org.easyssf.transmitter.registry.SsfTransmitters;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.stream.InMemorySsfStreamStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.nimbusds.jose.util.JSONObjectUtils;
import com.nimbusds.jwt.SignedJWT;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * Several transmitters in one application, one per tenant, that share their stores: what
 * belongs to one issuer is not seen by another.
 */
class SsfTransmittersTests {

    private static final String ACME = "https://ssf.example/tenants/acme";

    private static final String GLOBEX = "https://ssf.example/tenants/globex";

    /** a tenant with a host of its own, and the path of another tenant's issuer */
    private static final String INITECH = "https://initech.ssf.example";

    private static final SsfSubject USER = SsfSubject.from(SsfSubjectIdentifiers.email("user@example.com"));

    private final InMemorySsfStreamStore streamStore = new InMemorySsfStreamStore();

    private final InMemorySsfOutboxStore outboxStore = new InMemorySsfOutboxStore();

    private final SsfTransmitter acme = transmitter(ACME, "CaepSessionRevoked");

    private final SsfTransmitter globex = transmitter(GLOBEX, "CaepSessionRevoked", "CaepCredentialChange");

    private final SsfTransmitter initech = transmitter(INITECH, "CaepSessionRevoked");

    /** every tenant has a receiver that is called "receiver", with a token of its own */
    private final SsfReceiverAuthenticator authenticator = (request) -> {
        if (request.authorization() == null) {
            return SsfReceiverAuthenticator.Result.missing();
        }
        return request.authorization().equals("Bearer token-of-" + request.issuer())
                ? SsfReceiverAuthenticator.Result.of("receiver") : SsfReceiverAuthenticator.Result.rejected();
    };

    private final SsfTransmitterEndpoints endpoints = new SsfTransmitterEndpoints(
            SsfTransmitters.of(this.acme, this.globex, this.initech), this.authenticator);

    private SsfTransmitter transmitter(String issuer, String... eventsSupported) {
        // each tenant has its settings and its key; the store and the outbox are shared
        return SsfTransmitter
            .builder(SsfTransmitterSettings.builder(issuer).eventsSupported(eventsSupported).build(),
                    NimbusSsfSetSigner.generate())
            .streamStore(this.streamStore)
            .outboxStore(this.outboxStore)
            .build();
    }

    @AfterEach
    void close() {
        this.acme.close();
        this.globex.close();
        this.initech.close();
    }

    private SsfEndpointResponse call(String method, String url, String token, Map<String, Object> body) {
        return this.endpoints
            .handle(new SsfEndpointRequest(method, URI.create(url), (token != null) ? "Bearer " + token : null,
                    (body != null) ? JSONObjectUtils.toJSONString(body) : null));
    }

    private static Map<String, Object> json(SsfEndpointResponse response) {
        try {
            return JSONObjectUtils.parse(response.body());
        }
        catch (ParseException ex) {
            throw new AssertionError("not a JSON object: " + response.body(), ex);
        }
    }

    private SsfStreamConfiguration createStream(String issuer) {
        SsfEndpointResponse created = call("POST", issuer + "/streams", "token-of-" + issuer,
                SsfStreamRequest.poll(List.of("CaepSessionRevoked", "CaepCredentialChange"), null).claims());
        assertThat(created.status()).isEqualTo(201);
        return SsfStreamConfiguration.from(json(created));
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> poll(SsfStreamConfiguration stream) {
        SsfEndpointResponse response = call("POST", stream.deliveryEndpointUrl().toString(),
                "token-of-" + stream.issuer(), Map.of());
        assertThat(response.status()).isEqualTo(200);
        return (Map<String, String>) json(response).get("sets");
    }

    @Test
    void tokenOfOneTenantIsNotAcceptedByAnother() {
        assertThat(call("GET", ACME + "/streams", "token-of-" + GLOBEX, null).status()).isEqualTo(401);
        assertThat(call("GET", INITECH + "/streams", "token-of-" + ACME, null).status()).isEqualTo(401);
        assertThat(call("GET", ACME + "/streams", "token-of-" + ACME, null).status()).isEqualTo(200);
    }

    @Test
    void streamOfOneTenantIsNotFoundThroughAnother() {
        SsfStreamConfiguration stream = createStream(ACME);
        String query = "?stream_id=" + stream.streamId();

        assertThat(call("GET", GLOBEX + "/streams" + query, "token-of-" + GLOBEX, null).status()).isEqualTo(404);
        assertThat(call("GET", GLOBEX + "/status" + query, "token-of-" + GLOBEX, null).status()).isEqualTo(404);
        assertThat(call("DELETE", GLOBEX + "/streams" + query, "token-of-" + GLOBEX, null).status()).isEqualTo(404);
        assertThat(
                call("POST", GLOBEX + "/verify", "token-of-" + GLOBEX, Map.of("stream_id", stream.streamId())).status())
            .isEqualTo(404);
        assertThat(call("POST", GLOBEX + "/poll/" + stream.streamId(), "token-of-" + GLOBEX, Map.of()).status())
            .isEqualTo(404);
        assertThat(call("GET", GLOBEX + "/streams", "token-of-" + GLOBEX, null).body()).isEqualTo("[]");
        // and it is still there
        assertThat(call("GET", ACME + "/streams" + query, "token-of-" + ACME, null).status()).isEqualTo(200);
    }

    @Test
    void eventOfOneTenantIsNotDeliveredToAnother() throws Exception {
        SsfStreamConfiguration acmeStream = createStream(ACME);
        SsfStreamConfiguration globexStream = createStream(GLOBEX);

        assertThat(this.acme.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER)).hasSize(1);
        assertThat(poll(globexStream)).isEmpty();
        Map<String, String> sets = poll(acmeStream);
        assertThat(sets).hasSize(1);
        SignedJWT set = SignedJWT.parse(sets.values().iterator().next());
        assertThat(set.getJWTClaimsSet().getIssuer()).isEqualTo(ACME);
        // signed with the key of that tenant
        assertThat(set.getHeader().getKeyID()).isEqualTo(keyId(this.acme)).isNotEqualTo(keyId(this.globex));
    }

    @SuppressWarnings("unchecked")
    private static String keyId(SsfTransmitter transmitter) {
        return (String) ((List<Map<String, Object>>) transmitter.jwkSet().get("keys")).get(0).get("kid");
    }

    @Test
    void receiversOfTheSameNameHaveAStreamAtEachTenant() {
        SsfStreamConfiguration acmeStream = createStream(ACME);
        SsfStreamConfiguration globexStream = createStream(GLOBEX);
        SsfStreamConfiguration initechStream = createStream(INITECH);

        assertThat(acmeStream.issuer()).isEqualTo(ACME);
        assertThat(acmeStream.deliveryEndpointUrl()).hasToString(ACME + "/poll/" + acmeStream.streamId());
        assertThat(globexStream.issuer()).isEqualTo(GLOBEX);
        assertThat(initechStream.deliveryEndpointUrl()).hasToString(INITECH + "/poll/" + initechStream.streamId());
        // each tenant delivers what it supports
        assertThat(acmeStream.eventsDelivered()).containsExactly(SsfEventTypes.CAEP_SESSION_REVOKED);
        assertThat(globexStream.eventsDelivered()).containsExactly(SsfEventTypes.CAEP_SESSION_REVOKED,
                SsfEventTypes.CAEP_CREDENTIAL_CHANGE);
        // one stream per receiver, at each of them
        assertThat(call("POST", ACME + "/streams", "token-of-" + ACME, Map.of()).status()).isEqualTo(409);
    }

    @Test
    void metadataIsThatOfTheIssuerTheUrlIsBelow() {
        assertThat(json(call("GET", "https://ssf.example/.well-known/ssf-configuration/tenants/acme", null, null)))
            .containsEntry("issuer", ACME)
            .containsEntry("jwks_uri", ACME + "/jwks");
        assertThat(json(call("GET", "https://ssf.example/.well-known/ssf-configuration/tenants/globex", null, null)))
            .containsEntry("issuer", GLOBEX);
        assertThat(json(call("GET", "https://initech.ssf.example/.well-known/ssf-configuration", null, null)))
            .containsEntry("issuer", INITECH);
        assertThat(json(call("GET", ACME + "/jwks", null, null))).isEqualTo(this.acme.jwkSet());
        assertThat(SsfTransmitterEndpoints.metadataPath(ACME)).isEqualTo("/.well-known/ssf-configuration/tenants/acme");
    }

    @Test
    void requestThatIsBelowNoIssuerIsNotFound() {
        // no tenant of that name, and no transmitter at the host without a path
        assertThat(call("GET", "https://ssf.example/tenants/unknown/streams", "x", null).status()).isEqualTo(404);
        assertThat(call("GET", "https://ssf.example/.well-known/ssf-configuration", null, null).status())
            .isEqualTo(404);
        assertThat(call("GET", "https://ssf.example/streams", "x", null).status()).isEqualTo(404);
        // the path of one tenant at the host of another
        assertThat(call("GET", "https://initech.ssf.example/.well-known/ssf-configuration/tenants/acme", null, null)
            .status()).isEqualTo(404);
        assertThat(call("GET", "https://other.example/tenants/acme/streams", "token-of-" + ACME, null).status())
            .isEqualTo(404);
        // a tenant whose name starts like another's
        assertThat(call("GET", "https://ssf.example/tenants/acme2/streams", "token-of-" + ACME, null).status())
            .isEqualTo(404);
    }

    @Test
    void requestWithoutHostIsNotARequest() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new SsfEndpointRequest("GET", URI.create("/tenants/acme/streams"), null, null));
    }

    @Test
    void hostIsNotCaseSensitiveAndThePortOfHttpsMayBeNamed() {
        assertThat(call("GET", "https://SSF.example/tenants/acme/jwks", null, null).status()).isEqualTo(200);
        assertThat(call("GET", "https://ssf.example:443/tenants/acme/jwks", null, null).status()).isEqualTo(200);
        assertThat(call("GET", "https://ssf.example:8443/tenants/acme/jwks", null, null).status()).isEqualTo(404);
    }

    @Test
    void transmitterOfATenantIsResolvedWhenItIsAskedFor() {
        List<String> asked = new java.util.ArrayList<>();
        SsfTransmitterResolver resolver = (issuer) -> {
            asked.add(issuer);
            return issuer.equals(ACME) ? Optional.of(this.acme) : Optional.empty();
        };
        SsfTransmitterEndpoints endpoints = new SsfTransmitterEndpoints(resolver, this.authenticator);

        assertThat(endpoints.handle(new SsfEndpointRequest("GET", URI.create(ACME + "/jwks"), null, null)).status())
            .isEqualTo(200);
        assertThat(endpoints
            .handle(new SsfEndpointRequest("GET",
                    URI.create("https://ssf.example/.well-known/ssf-configuration/tenants/acme"), null, null))
            .status()).isEqualTo(200);
        assertThat(endpoints
            .handle(new SsfEndpointRequest("POST", URI.create(ACME + "/poll/stream-1"), "Bearer token-of-" + ACME,
                    "{}"))
            .status()).isEqualTo(404);
        // the issuer is read off the URL: one transmitter is asked for, not all are tried
        assertThat(asked).containsExactly(ACME, ACME, ACME);

        asked.clear();
        assertThat(endpoints.handle(new SsfEndpointRequest("GET", URI.create(GLOBEX + "/jwks"), null, null)).status())
            .isEqualTo(404);
        assertThat(asked).containsExactly(GLOBEX, "https://ssf.example:443/tenants/globex");
    }

    @Test
    void transmittersAreRegisteredAndUnregisteredWhileRunning() {
        SsfTransmitters transmitters = SsfTransmitters.of(this.acme);
        // the two sides of the registry: one puts transmitters in service, the other
        // finds them
        SsfTransmitterRegistrar registrar = transmitters;
        SsfTransmitterResolver resolver = transmitters;
        SsfTransmitterEndpoints endpoints = new SsfTransmitterEndpoints(resolver, this.authenticator);
        SsfEndpointRequest request = new SsfEndpointRequest("GET", URI.create(GLOBEX + "/jwks"), null, null);
        assertThat(endpoints.handle(request).status()).isEqualTo(404);

        registrar.register(this.globex);
        assertThat(endpoints.handle(request).status()).isEqualTo(200);
        assertThat(transmitters.resolve(GLOBEX)).containsSame(this.globex);
        assertThatIllegalArgumentException().isThrownBy(() -> registrar.register(this.globex));

        assertThat(registrar.unregister(GLOBEX)).containsSame(this.globex);
        assertThat(registrar.unregister(GLOBEX)).isEmpty();
        assertThat(endpoints.handle(request).status()).isEqualTo(404);
        assertThat(transmitters.resolve(ACME)).containsSame(this.acme);
    }

    @Test
    void transmittersDelegateToWhatTheApplicationGivesThem() {
        InMemorySsfTransmitterRegistry registry = new InMemorySsfTransmitterRegistry();
        List<String> registered = new java.util.ArrayList<>();
        SsfTransmitterRegistrar announcing = new SsfTransmitterRegistrar() {
            @Override
            public void register(SsfTransmitter transmitter) {
                registry.register(transmitter);
                registered.add("+" + transmitter.getIssuer());
            }

            @Override
            public Optional<SsfTransmitter> unregister(String issuer) {
                registered.add("-" + issuer);
                return registry.unregister(issuer);
            }
        };
        SsfTransmitters transmitters = new SsfTransmitters(registry, announcing);

        assertThat(transmitters.resolve(ACME)).isEmpty();
        transmitters.register(this.acme);
        assertThat(transmitters.resolve(ACME)).containsSame(this.acme);
        assertThat(registry.all()).containsExactly(this.acme);
        // a registrar that only passes transmitters on lists none
        assertThat(transmitters.all()).isEmpty();
        assertThat(transmitters.unregister(ACME)).containsSame(this.acme);
        assertThat(transmitters.resolve(ACME)).isEmpty();
        assertThat(registered).containsExactly("+" + ACME, "-" + ACME);
    }

    @Test
    void registryInMemoryListsWhatIsRegistered() {
        InMemorySsfTransmitterRegistry registry = new InMemorySsfTransmitterRegistry();
        assertThat(registry.all()).isEmpty();
        registry.register(this.acme);
        registry.register(this.globex);
        assertThat(registry.all()).containsExactlyInAnyOrder(this.acme, this.globex);
        // and so do the transmitters that are held in memory
        SsfTransmitters transmitters = SsfTransmitters.of(this.acme, this.globex);
        assertThat(transmitters.all()).containsExactlyInAnyOrder(this.acme, this.globex);
        transmitters.unregister(ACME);
        assertThat(transmitters.all()).containsExactly(this.globex);
        assertThatIllegalArgumentException().isThrownBy(() -> registry.register(this.acme));
        registry.unregister(ACME);
        assertThat(registry.all()).containsExactly(this.globex);
    }

}
