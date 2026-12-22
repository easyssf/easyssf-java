package org.easyssf.transmitter;

import java.net.URI;
import java.text.ParseException;
import java.util.List;
import java.util.Map;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.delivery.InMemorySsfEventQueue;
import org.easyssf.transmitter.http.SsfEndpointRequest;
import org.easyssf.transmitter.http.SsfEndpointResponse;
import org.easyssf.transmitter.http.SsfTransmitterEndpoints;
import org.easyssf.transmitter.metadata.DefaultSsfTransmitterMetadataProvider;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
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

    private final InMemorySsfEventQueue eventQueue = new InMemorySsfEventQueue();

    private final SsfTransmitter acme = transmitter(ACME, "CaepSessionRevoked");

    private final SsfTransmitter globex = transmitter(GLOBEX, "CaepSessionRevoked", "CaepCredentialChange");

    private final SsfTransmitter initech = transmitter(INITECH, "CaepSessionRevoked");

    /** every tenant has a receiver that is called "receiver", with a token of its own */
    private final SsfReceiverAuthenticator authenticator = (issuer, authorization) -> {
        if (authorization == null) {
            return SsfReceiverAuthenticator.Result.missing();
        }
        return authorization.equals("Bearer token-of-" + issuer) ? SsfReceiverAuthenticator.Result.of("receiver")
                : SsfReceiverAuthenticator.Result.rejected();
    };

    private final SsfTransmitterEndpoints endpoints = new SsfTransmitterEndpoints(
            SsfTransmitters.of(this.acme, this.globex, this.initech), this.authenticator);

    private SsfTransmitter transmitter(String issuer, String... eventsSupported) {
        SsfTransmitter transmitter = new SsfTransmitter(new DefaultSsfTransmitterMetadataProvider(issuer),
                NimbusSsfSetSigner.generate());
        transmitter.setStreamStore(this.streamStore);
        transmitter.setEventQueue(this.eventQueue);
        transmitter.setEventsSupported(List.of(eventsSupported));
        return transmitter;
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
    void requestWithoutHostIsRoutedByItsPath() {
        assertThat(call("GET", "/tenants/acme/streams", "token-of-" + ACME, null).status()).isEqualTo(200);
        assertThat(json(call("GET", "/.well-known/ssf-configuration/tenants/globex", null, null)))
            .containsEntry("issuer", GLOBEX);
    }

    @Test
    void transmittersAreAddedAndRemovedWhileRunning() {
        SsfTransmitters transmitters = SsfTransmitters.of(this.acme);
        SsfTransmitterEndpoints endpoints = new SsfTransmitterEndpoints(transmitters, this.authenticator);
        SsfEndpointRequest request = new SsfEndpointRequest("GET", URI.create(GLOBEX + "/jwks"), null, null);
        assertThat(endpoints.handle(request).status()).isEqualTo(404);

        transmitters.add(this.globex);
        assertThat(endpoints.handle(request).status()).isEqualTo(200);
        assertThat(transmitters.forIssuer(GLOBEX)).containsSame(this.globex);
        assertThatIllegalArgumentException().isThrownBy(() -> transmitters.add(this.globex));

        assertThat(transmitters.remove(GLOBEX)).containsSame(this.globex);
        assertThat(endpoints.handle(request).status()).isEqualTo(404);
        assertThat(transmitters.all()).containsExactly(this.acme);
    }

}
