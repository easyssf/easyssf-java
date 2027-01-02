# easyssf-transmitter

An SSF transmitter without a web framework, for [#55](https://github.com/easyssf/easyssf-java/issues/55). It is a
proof of concept and **not published**: its purpose is to use the types of `easyssf-core` from the
producing side before easyssf 1.0 fixes them, and to be something the receiver can be tested
against without Keycloak. It is planned for release 0.11.0; until then its API changes without
notice. [doc/transmitter.md](../doc/transmitter.md) is the short tour, this README the reference.

What it does:

- publishes the transmitter metadata (SSF 1.0, section 7) and its JWK Set;
- lets a receiver create, read, update, replace and delete its stream, read and set its status,
  add and remove subjects, and ask for a verification event (section 8.1);
- signs one SET per event and stream (RFC 8417) and delivers it **polled** (RFC 8936) or
  **pushed** (RFC 8935);
- takes events of any type from the application: CAEP, RISC and SCIM Events, and with
  `SsfGenericEvent` the application's own (`publish(SsfEvent, SsfSubject)`).

What it leaves out on purpose: a web framework, which an integration brings (the Spring Boot
starter is one), and whatever [Limits](#limits) lists. A receiver has one stream by default. A
setting of the transmitter gives it two instead, one that is pushed to and one it polls, see
[Streams of a receiver](#streams-of-a-receiver). Receivers are known by a fixed token or as OAuth
2.0 clients, see [Receivers that are OAuth 2.0 clients](#receivers-that-are-oauth-20-clients).

## Using it

```java
SsfTransmitterSettings settings = SsfTransmitterSettings.builder("https://idp.example")
    .eventsSupported("CaepSessionRevoked", "CaepCredentialChange")
    .build();
SsfTransmitter transmitter = SsfTransmitter.builder(settings, NimbusSsfSetSigner.generate()).build();
SsfTransmitterEndpoints endpoints = new SsfTransmitterEndpoints(transmitter,
        new FixedTokenSsfReceiverAuthenticator("receiver", accessToken));

// when a session ends
transmitter.publish(
        SsfCaepEvent.builder(SsfEventTypes.CAEP_SESSION_REVOKED).reasonAdmin("en", "Logged out").build(),
        SsfSubject.issSub("https://idp.example", userId));
```

`SsfTransmitterSettings` holds what makes one transmitter differ from another: its issuer, the
events it supports, the delivery methods it offers, which subjects a stream gets by default, the
audience of its SETs. The metadata a transmitter publishes and the way it behaves both follow from
the settings. The things a transmitter works with (stores, outbox, pusher, executor, clock) go to
its builder; a transmitter does not change once it is built.

`SsfTransmitterEndpoints.handle` takes a request (method, URL, `Authorization`, body) and
returns status, headers and body. Whatever serves HTTP hands it every request below the issuer and
the one for `/.well-known/ssf-configuration`, or asks `handles(url)` whether a request is one for
a transmitter at all. `TestTransmitterServer` in the tests does that with the HTTP server of the
JDK, and [`easyssf-transmitter-spring-boot-starter`](../easyssf-transmitter-spring-boot-starter)
does it with Spring MVC, from properties.

| Endpoint, below the issuer | |
|---|---|
| `/.well-known/ssf-configuration` (before the path of the issuer) | transmitter metadata |
| `/jwks` | JWK Set |
| `/streams` | stream configuration: `POST`, `GET`, `PATCH`, `PUT`, `DELETE` |
| `/status` | stream status: `GET`, `POST` |
| `/subjects/add`, `/subjects/remove` | subjects of a stream, unless the transmitter has them switched off; without the colon the examples of the specification have, which some HTTP clients and proxies send percent-encoded. A receiver has the endpoints from the metadata |
| `/verify` | verification request |
| `/poll/{stream_id}` | poll delivery |

The metadata and the JWK Set are public documents, and a page of another origin may read them:
they are answered with `Access-Control-Allow-Origin: *`, and a preflight request for them is
answered (CORS). OpenID Connect Discovery recommends that, and so does the draft of SSF 1.1
(section 7.2), so that a client in a browser can find a transmitter and verify a SET.
`setCorsEnabled(false)` turns it off. The other endpoints need a token and never permit a request
of another origin. Whatever serves HTTP has to pass the headers `Origin`,
`Access-Control-Request-Method` and `Access-Control-Request-Headers` on with the request, and a
framework that answers preflight requests itself can ask `permitsCrossOrigin(url)`.

## Several transmitters, one per tenant

A transmitter is one issuer. An application with tenants has a transmitter for each, with its own
metadata, signing key and supported events, reached under a host or a path of its own (SSF 1.0,
section 7.2):

```java
SsfTransmitters transmitters = new SsfTransmitters();
for (SsfTransmitterSettings tenant : settingsOfTheTenants) {
    transmitters.register(SsfTransmitter.builder(tenant, signerOf(tenant))
        .streamStore(streamStore)       // shared
        .subjectStore(subjectStore)
        .outboxStore(outboxStore)
        .build());
}
SsfTransmitterEndpoints endpoints = new SsfTransmitterEndpoints(transmitters, authenticator);

transmitters.resolve(issuerOf(tenant)).orElseThrow().publish(event, subject);
```

- A request goes to the transmitter whose issuer its URL is below, so `SsfEndpointRequest` takes
  the URL as the receiver called it, with scheme and host. The issuer is read off the URL, not
  searched for.
- `SsfTransmitters` is the one object to find and to register transmitters. It holds them in
  memory unless it is given the application's own `SsfTransmitterResolver` and
  `SsfTransmitterRegistrar`. For many tenants, or tenants that come and go, the application
  supplies a resolver that finds the transmitter with an issuer when it is asked for, from a
  database for example.
- The transmitters may share one stream store, one outbox and one pusher. Every operation of
  `SsfStreamStore` and `SsfOutboxStore` names the issuer, and a stream identifier is unique for
  its issuer only: an event published for one tenant does not reach the streams of another, and a
  receiver of one tenant cannot read a stream of another by its identifier.
- `SsfReceiverAuthenticator` is asked with the issuer that is called: a token for one tenant is
  not a token for another, and a receiver name is unique for one transmitter only.
- Transmitters are registered and unregistered while the application runs. One that leaves
  deletes its streams first with `streamManagementService().deleteStreams()`, so that nothing of
  it stays in the shared stores.

## The parts

| Part | Does | Replace it to |
|---|---|---|
| `SsfTransmitter` | One issuer: its settings, metadata and keys, and `publish` | |
| `SsfStreamReaderService`, `SsfStreamManagementService`, one default implementation | The operations of the stream management API without HTTP: reading configuration and status, and everything that changes a stream | |
| `SsfStreamAdministrationService`, the same implementation | What the application does with the streams of all receivers; tells a receiver of a status with a stream updated event | |
| `SsfOutboxAdministration` | The outbox of a transmitter for whoever operates it: counts, dead letters, retry, delete | |
| `SsfPollService`, default implementation (`delivery.poll`) | Answers the poll requests of receivers from the outbox, at once | hold requests (long polling), count what is fetched |
| `SsfEventDispatcher` | Gets an event to the streams it is for: which streams, and a signed SET for each, handed to the delivery | |
| `SsfSetDelivery`, `SsfOutboxSetDelivery` | Sees that a signed SET reaches its receiver; the default writes it into the outbox and pushes from there | deliver through a message broker, see [Delivery](#delivery) |
| `SsfTransmitterSettings` | Issuer, supported events, delivery methods, default subjects, audience: what differs between tenants | |
| `SsfTransmitterMetadataProvider`, default implementation | Makes the metadata out of the settings and says where the endpoints are; stateless | publish other endpoint locations or more members |
| `SseTransmitterMetadataProvider`, default implementation | Makes the metadata of the legacy profile out of the one above | |
| `SsfReceiverRegistration`, `SsfReceiverRegistrationStore`, in memory | What the transmitter knows of a receiver: its client, what it may get, where it may be pushed to, its profile, and attributes of the application; found by name and by client | keep the receivers in a database |
| `SsfSetSigner`, `NimbusSsfSetSigner` | Signs SETs, publishes the keys | sign in a KMS or HSM |
| `SsfSetFactory` | The claims of a SET, in the shape of the profile of its receiver | |
| `SsfStreamStore`, in memory | Streams with their status, when they were created and changed, and attributes of the application, by issuer | keep streams in a database |
| `SsfStreamSubjectStore`, in memory | Which stream follows or leaves out which subject, asked from the subject | keep thousands of registrations in a database, or at the user as an identity provider does |
| `SsfPushEndpointPolicy`, `standard()` | Whether the transmitter pushes to the URL a receiver names for its stream, asked with the receiver and its registration when a stream is created or its delivery changed, and again before every push | allow the hosts of a customer only; `SsfPushEndpointPolicy.standard().and(...)` keeps the rules of the library (https, the patterns of the registration), see [Where the transmitter pushes](#where-the-transmitter-pushes) |
| `SsfSecretStore`, `plain()` | Where the `authorization_header` a receiver wants on its pushes is kept: the stream is stored with what `store` returns in its place, and the header is asked for right before a push | keep the header in a vault and a reference with the stream, see [The header of a push](#the-header-of-a-push) |
| `SsfPushAuthorizer`, `header()` | Sends the request of a push in the way its receiver takes it for authorized; set on the pusher (`SsfHttpSetPusher.setAuthorizer`) | an access token of the transmitter's own, DPoP, a client certificate per receiver, see [Authorizing a push](#authorizing-a-push) |
| `SsfStreamEventFilter`, accepts all | Whether an event about a subject is one for a stream at all | say which receiver may learn of which subject |
| `SsfSubjectMapper`, the subject as it is (`stream`) | The subject a receiver is told for a subject of the application, and back for the subjects it adds and removes | give every receiver identifiers of its own, see [Subjects as a receiver knows them](#subjects-as-a-receiver-knows-them) |
| `SsfEventMapper`, the payload as it is (`stream`) | The payload of an event for a receiver; both mappers get an `SsfEventMappingContext` | map subjects inside the payload, leave members out for a receiver |
| `SsfSubjectMatcher`, none (`stream`) | Which subjects a receiver registered stand for the subject of an event besides itself | have a trust domain stand for its workloads (`uriOrigin()`), a group for its members |
| `SsfOutboxStore`, in memory (`outbox`) | The SETs that wait for delivery and what became of them: attempts, next attempt, last error, by issuer and stream | keep them in a database, as a transactional outbox |
| `SsfOutboxDrainer`, `SsfOutboxSettings`, `SsfOutboxBackoff` | Claims what is due, has it delivered, records the result; gives up and tidies | change attempts, backoff, retention, batch size |
| `SsfTransmitterLock`, for one process (`lock`) | Keeps the drainers of several nodes from claiming at the same instant, and two nodes from changing the streams of a transmitter at the same instant | a lock of the database or the cluster |
| `SsfOutboxListener`, none | Is told what was delivered, tried again, put off and given up | an alarm for dead letters |
| `SsfTransmitterObservations`, none | Is told of the publication of an event, the SETs queued for it and their pushes, and hands the outbox what links them | trace an event through the transmitter, see [Tracing](#tracing) |
| `SsfTransmitterThreads`, virtual threads (`thread`) | Where the threads come from that the transmitter starts: the timers and ticks of the outbox, its deliveries, the check for streams that went quiet; a method for each | name them, use platform threads, take them from a factory of the container |
| `SsfTransmitterMetrics`, none; `MicrometerSsfTransmitterMetrics` (`metrics`) | Is told which streams got an event and which did not, of pushes and their duration, polls, verification events and refused verification requests, and SETs that were given up; the Micrometer one adds a gauge of the outbox | record in another way |
| `SsfPushDeliveryHandler` (`delivery.push`) | Pushes an entry of the outbox to where its stream points now | |
| `SsfSetPusher`, `SsfHttpSetPusher`, `JdkSsfSetPusher` (`delivery.push`) | One RFC 8935 request | push with the `SsfHttpClient` of a framework (`new SsfHttpSetPusher(client)`), trust other certificates |
| `SsfReceiverAuthenticator`, fixed token, `anyOf` for several, `forIssuer` for the receivers of one tenant | Tells which receiver is calling which transmitter and what it may do there (`SsfReceiverAccess`), from the request: method, URL, headers, client certificate | validate OAuth 2.0 access tokens, also ones bound to a certificate or a key |
| `SsfTransmitterEndpoints` | Maps HTTP requests onto the transmitters | |

## What a receiver may do

An authenticator says who is calling and with what access (CAEP Interoperability Profile 1.0,
section 2.7): `READ` (`ssf.read`) for reading the configuration and the status of its streams and
for polling them, `MANAGE` (`ssf.manage`) for everything. A request that needs more access than
its caller has is answered with 403 and `insufficient_scope` (RFC 6750, section 3.1), and
credentials nobody knows are answered with 401. A receiver with a fixed token may do everything
unless it is given `READ`. The profile does not name the poll endpoint; this transmitter opens it
to `READ`.

## For an integration with a framework

Besides the parts above, the library has what an integration with a framework needs, so that a
second integration does not write it again. The Spring Boot starter uses all of it:

- `SsfTransmitterEndpoints.mayHandle(path)` tells by the path alone whether a request may be one
  for a transmitter. `handles(uri)` asks the `SsfTransmitterResolver`, which may look into a
  database. Where a thread must not block, such as the event loop of a server, call `mayHandle`
  there and `handles` on a thread that may block.
- `SsfTransmitterEndpoints.setMaxRequestSize` sets the largest request body, 256 KiB by default; a
  larger one is answered with 413. The adapter reads one byte more than `getMaxRequestSize()` at
  most and hands over what it has. An integration sets the limit of its configuration with
  `setDefaultMaxRequestSize`, which does not replace a limit an application set itself.
- `NimbusSsfSetSigner.ofJwk(json)` and `ofJwkSet(json)` read the signing keys as a file or a secret
  holds them.
- `SsfOutboxHealth` tells whether the outbox can be reached, for a health check, and keeps its
  answer for ten seconds.
- `SsfTransmitters.all()` lists the transmitters that are in service, to close them when the
  application stops.
- `SsfReceiverSettings` (`receiver`) is a receiver as a configuration names it: its registration,
  and its fixed access token or the client it is. `SsfReceiverSettings.register` writes them to the
  store for a transmitter and `fixedTokenAuthenticators` knows the ones with a token. What is
  refused is refused there, with a `SsfReceiverSettingsException` that names the receiver and the
  setting. The integration reports the setting by the name of its property.
- `SsfOAuth2Receivers.authenticators` (`auth.oauth2`) builds the authenticators for the receivers
  that are clients of other authorization servers. It builds them from their `SsfReceiverSettings`
  (issuer, JWK Set URI, introspection) and the `SsfOAuth2Settings` that hold for all of them. It
  settles which receiver is verified here and which is asked about, and makes the refusals that go
  with it (the same client twice, an introspection endpoint without TLS, two authorization servers
  to ask). A framework resolves what is its own first, a client registration for instance, and
  hands over the rest.
- `SsfTransmitterCustomizer` and `SsfReceiverAuthenticatorContribution` (`auth`) are the two
  callbacks an application gives an integration: to change the transmitter before it is built, and
  to add a way to know receivers.
- `JdbcSsfTransmitterSchema.prepare(jdbc, tablePrefix, createTables)` in `easyssf-transmitter-jdbc`
  puts the tables in place before the stores are used: it creates and migrates them, or requires
  them to be there and at the schema of this release. A refusal names the script to apply; an
  integration adds the name of its setting.
- `SsfAccessTokenVerifierFactory.nimbus(httpClient)` is the factory of verifiers an integration
  without JWT verification of its own hands to `SsfOAuth2Receivers.authenticators`.

## Receivers that are OAuth 2.0 clients

A receiver that calls with an access token of an authorization server is authenticated by one
of the authenticators of `org.easyssf.transmitter.auth.oauth2`. They know no framework; an
integration hands them what its framework already has:

| Authenticator | For | What the framework hands over |
|---|---|---|
| `IssuerSsfReceiverAuthenticator` | Access tokens that are JWTs (RFC 9068) of the authorization servers that are named | An `SsfAccessTokenVerifier` for each issuer: it verifies signature, issuer and expiry and returns the claims. A JWT decoder of the framework does that |
| `IntrospectionSsfReceiverAuthenticator` | Opaque tokens, and tokens whose revocation has to be seen at once | An `SsfTokenIntrospector`; `HttpSsfTokenIntrospector` calls the introspection endpoint (RFC 7662) with the `SsfHttpClient` |
| `AccessTokenSsfReceiverAuthenticator` | The base of both, and of an authenticator for another source of tokens | The token as an `AccessToken`: client, scopes, whether the client got it for itself, and `cnf` |

The base holds what is the same for all of them. The scopes decide the access (`ssf.manage`,
`ssf.read`). Only a token the client got for itself is accepted unless that is switched off. A
client that is registered as a receiver has the name and at most the access of its registration.
A token that is bound to its holder is accepted from that holder only. A token bound to a
client certificate (RFC 8705) is compared with the certificate of the request. A token bound to
a key (DPoP, RFC 9449) needs an `SsfDpopProofVerifier`, which verifies the proof of the request;
without one such a token is refused.

```java
IssuerSsfReceiverAuthenticator authenticator = new IssuerSsfReceiverAuthenticator(
        Map.of(new IssuerSsfReceiverAuthenticator.Client("https://login.acme.example", "ssf-client"), "acme"),
        (issuer) -> NimbusSsfAccessTokenVerifier.ofIssuer(issuer, httpClient));
authenticator.setReceiverRegistrations(receiverRegistrations);
```

`NimbusSsfAccessTokenVerifier` is such a verifier for an application or an integration that has
none. It verifies the signature with the keys of the issuer, which it reads from the issuer's
`jwk-set-uri` or finds through its metadata (OpenID Connect Discovery, then RFC 8414) with the
`SsfHttpClient`. It accepts RSA and EC algorithms and the types `at+jwt`, `application/at+jwt` and
`JWT`, and requires `iss` and an `exp` that has not passed.

An integration that verifies JWTs with what its framework has, and is given no `jwk-set-uri`,
finds the keys with `SsfAuthorizationServerMetadata.jwkSetUri(issuer, httpClient, settings)` and
not with the discovery of the framework. That way every URL that is called for the metadata, and
the `jwks_uri` it names, has to be https, of this machine, or allowed by
`SsfOAuth2Settings.insecureUrlPatterns`. The Spring Boot starter does it that way.

`NimbusSsfDpopProofVerifier` verifies the DPoP proof of a request by the rules of RFC 9449,
section 4.3: a signed JWT of the type `dpop+jwt` with an RSA or EC algorithm, signed with the
public key in its header, made for the method and the URL of the request within the last minute,
and not used before. An `SsfDpopProofStore` remembers the proofs that were used, in memory by
default (`InMemorySsfDpopProofStore`, 100,000 proofs, refusing further ones while it is full).
Several instances of an application need a store they share to refuse a proof one of them has
seen.

The Spring Boot starter hands over the `JwtDecoder` and the DPoP proof decoder of Spring
Security instead (`JwtDecoderSsfAccessTokenVerifier`, `SpringSsfDpopProofVerifier`).

## Receiver registrations

A receiver need not be registered. An unregistered receiver gets what the transmitter offers to
everybody. An `SsfReceiverRegistration` limits and describes one receiver of one transmitter:

| | |
|---|---|
| `clientId` | The OAuth 2.0 client the receiver is. The code that authenticates a request finds the registration by the client of an access token, with `findByClientId`. |
| `events` | The event types it may get, out of the ones the transmitter supports: the `events_supported` of its streams. |
| `deliveryMethods` | The delivery methods it may ask for. |
| `pushEndpointPatterns` | Where the transmitter may push its SETs: exact URLs, or URLs with `*` at the end. Without them the transmitter pushes wherever the receiver says, to any https URL. |
| `tracePropagation` | Whether the pushes to this receiver carry the trace context of the transmitter (`traceparent`), so that the receiver continues the trace of the event. Not by default: it tells the receiver the trace identifiers of the transmitter. See [Tracing](#tracing). |
| `audience` | The `aud` of its SETs. |
| `access` | The most it may do, whatever its credentials allow. |
| `profile` | The version of the protocol it speaks, see below. |
| `minVerificationInterval` | How long it has to wait between two verification requests, where that differs from the transmitter's; `Duration.ZERO` for no limit. |
| `attributes` | What the application keeps with it; the transmitter does not look at it. |

```java
SsfReceiverRegistrationStore receivers = new InMemorySsfReceiverRegistrationStore();
receivers.save(issuer, SsfReceiverRegistration.builder("acme")
    .clientId("acme-client")
    .events("CaepSessionRevoked")
    .pushEndpointPatterns("https://acme.example/ssf/*")
    .build());
SsfTransmitter transmitter = SsfTransmitter.builder(settings, signer).receiverRegistrationStore(receivers).build();

transmitter.receiverRegistration("acme");   // wherever something is decided about a receiver
```

Every operation of the store names the issuer: a receiver and a client are known for their
transmitter only.

## The legacy profile, SSE

Some receivers were built against the drafts before SSF 1.0, published as the Shared Signals and
Events Framework, and never moved on; Apple Business Manager and Apple School Manager are such.
A transmitter speaks to them with `SsfProfile.SSE_CAEP` next to `SSF_1_0`
(`SsfTransmitterSettings.builder(issuer).profiles(SSF_1_0, SSE_CAEP)`), and a receiver is one of
them by its registration (`profile(SsfProfile.SSE_CAEP)`). For that receiver:

- **Metadata** is at `/.well-known/sse-configuration` followed by the path of the issuer: the
  metadata of SSF 1.0 without `spec_version`, `status_endpoint`, `authorization_schemes` and
  `default_subjects`, with the delivery methods named as the drafts named them
  (`https://schemas.openid.net/secevent/risc/delivery-method/push` and `.../poll`). The
  endpoints are the same.
- **A stream** may name its delivery method either way and gets back the name it used. `iss`,
  `aud` and `format` in its request are ignored.
- **A SET** has no `sub_id` and no `txn`. Each event has a `subject`: the members of a complex
  subject side by side, a simple subject as its `user`.

A receiver of SSF 1.0 at the same transmitter notices nothing of it, and a transmitter that does
not have the profile answers 404 for the legacy metadata. The behaviour follows the SSF
transmitter of Keycloak, which is used with Apple Business Manager, with one difference: Keycloak
keeps only a fixed list of event members in a legacy SET, this transmitter keeps them all.
It has not been tried against Apple Business Manager itself.

## Delivery

A signed SET goes to an `SsfSetDelivery`. The default, `SsfOutboxSetDelivery`, writes it into the
outbox as an entry owned by its stream, and an entry is in one of four states:

| Status | Means |
|---|---|
| `PENDING` | waits to be pushed, or to be fetched with the next poll |
| `HELD` | its stream is paused; it becomes pending when the stream is enabled again |
| `DELIVERED` | the receiver accepted the push or acknowledged it in a poll request; kept for an hour so that the same SET is not queued twice |
| `DEAD_LETTER` | given up: the receiver refused it (`setErrs`, or an error response to a push), every attempt failed, or it waited too long; kept for a week from then on for whoever operates the transmitter, with the time (`SETTLED_AT`) and the cause (`DEAD_LETTER_CAUSE`: `ATTEMPTS_EXHAUSTED`, `HANDLER` for a refusal, `ORPHANED`, `PENDING_MAX_AGE`, `RECEIVER_ERROR` for an error the receiver reported when it fetched the SET) |

A disabled stream drops what waits and what comes (SSF 1.0, section 8.1.2), and so does a stream
that is deleted. Two events are about the stream itself and are not held or dropped with the rest:
the stream updated event that tells the receiver of the status, and a verification event if the
registration of the receiver says it gets those whatever the status
(`verificationRegardlessOfStatus`). Poll requests are answered at once, also with `returnImmediately: false`.

### Push

A drainer pushes one SET per request, the SETs of one stream in the order they were queued unless a
push failed (see [Limits](#limits)). It runs when a SET is queued and every five seconds. One tick
claims the entries that are due, which marks them as its own for five minutes without locking
anything. It then pushes them and records each result if the entry is still its own:

| The receiver | The entry |
|---|---|
| accepts the SET | is delivered |
| refuses it with 400 (RFC 8935, section 2.3) | is given up, as it would be refused again |
| answers with more than `JdkSsfSetPusher` reads, 64 KiB by default (`setMaxResponseSize`), or takes longer than its timeout, body included | is tried again like any failed push; the body is not read to its end |
| answers 429 or 503 with `Retry-After` | is put off until then; no attempt is counted |
| fails in another way, or cannot be reached | is tried again after 1 s, 5 s, 30 s, 2 min, 10 min, 1 h, 6 h and 24 h, and given up after the ninth attempt |

After a failure the drainer leaves the other SETs of that stream for the next tick: a receiver that
is down is tried once per tick, not once per SET. A SET whose stream is gone is given up as
orphaned. A SET whose stream is polled by now is not given up: the drainer hands it over to the poll
with whatever else waits for that stream, and if that fails it looks at the SET again a moment
later, without counting an attempt. A push that is under way when its stream becomes a polled one is
finished first: if the receiver accepts the SET it is delivered and not offered to the poll as well,
and if the push fails the SET is handed over with the next look at it. A stream that is paused while
a push is under way leaves that push to finish as well: a SET the receiver accepts is delivered and
not pushed again when the stream is enabled, and one whose push fails is tried again when the stream
is enabled, or given up if that was its last attempt: the push was made while the stream was
enabled, and it counts. A SET is pushed to the endpoint its stream has when it is pushed. Delivery
is at least once: a node that dies between the push and recording it leaves the entry to be pushed
again when its claim has run out, and receivers ignore a `jti` they have seen.

`SsfOutboxSettings` changes the numbers, per kind of entry (`ssf-push`, `ssf-poll`): batch size,
backoff, interval, how long a claim lasts, a time budget per tick, a share per stream in a batch so
that one stream cannot fill it, the number of streams a tick pushes to at the same time, and how
long entries may wait and are kept. A polled SET nobody fetched is given up after a week. The time a
settled entry is kept counts from when it was settled, that is delivered or given up. A kind is kept
in lower case, whatever way it is written (`SsfOutboxKinds.of`): an application that keeps entries
of its own in the outbox under a kind of its own gets the same kind for `APP-MAIL` and `app-mail` in
memory and in every database.

### Another store, another transport

- **A database.** An `SsfOutboxStore` on a database keeps the SETs across restarts. When `enqueue`
  takes part in the transaction of the application, it queues an event if and only if what caused
  it was stored. Several nodes then drain one outbox: one at a time under an
  `SsfTransmitterLock` they share, or all at once with `SsfOutboxSettings.parallel`, each claiming
  the oldest due SET of streams that have nothing under way. A store has to pass
  `SsfOutboxStoreContract` in the tests.
  [`easyssf-transmitter-jdbc`](../easyssf-transmitter-jdbc) is that store, for PostgreSQL, MySQL,
  MariaDB, Oracle Database and Microsoft SQL Server.
- **A message broker.** A log such as Kafka cannot be an outbox store, which needs entries that
  are found and changed one by one. It replaces the delivery instead: an `SsfSetDelivery` that
  produces each SET to a topic with the receiver as its key, and consumers that push with an
  `SsfSetPusher` and read the result with `SsfPushDeliveryHandler.resultOf`. Poll delivery needs
  entries that are acknowledged by `jti` in any order (RFC 8936, section 2.4), so
  `SsfSetDelivery.routing(push, poll)` keeps the outbox for polled streams.
- **Change data capture.** `SsfOutboxSetDelivery.builder(...).pushDrainerEnabled(false)` writes the
  entries and pushes nothing; something else reads the table and carries them on.

### Where the transmitter pushes

A receiver names the URL of its stream and the transmitter calls it, from inside the network it
runs in. An `SsfPushEndpointPolicy` decides whether the transmitter makes that call:

```java
SsfTransmitter.builder(settings, signer)
    .pushEndpointPolicy(SsfPushEndpointPolicy.standard()            // https, the patterns of the registration
        .and(SsfPushEndpointPolicy.publicAddressesOnly())           // nothing inside the own network
        .and((endpointUrl, context) -> context.registration()       // and a rule of the application
            .filter((known) -> endpointUrl.getHost().equals(known.attributes().get("domain")))
            .isPresent() ? Optional.empty() : Optional.of("delivery.endpoint_url is not a host of this receiver")))
```

- `standard()` is the default: an https URL, or an http URL the settings name, that fits the
  `pushEndpointPatterns` of the registration of the receiver if it has any.
- `publicAddressesOnly()` refuses a host that is, or leads to, a loopback, private, link-local
  (the metadata services of cloud providers), shared or multicast address. It is not part of the
  default, as a transmitter may push to receivers next to it. A host that cannot be looked up is
  not refused; the push to it fails by itself.
- A policy gets the URL, the name of the receiver and its registration, and answers with the
  reason when it refuses. The receiver gets that reason with `invalid_request`.

The policy is asked when a stream is created or its delivery changed, and again right before every
push, because a host name may lead somewhere else by then. A SET for an endpoint that is refused
at that point is given up at once (`the push endpoint is not allowed: ...` among the dead letters,
outcome `not_allowed` of `easyssf.transmitter.push`) and can be queued anew. One gap stays open:
the connection looks the name up once more, and the name may change between the check and that
look-up. The policy is not asked for an `SsfSetDelivery` of the application, which pushes by its
own rules.

### The header of a push

A receiver may name an `authorization_header` the transmitter sends with every push (RFC 8935,
section 2). It is a credential the transmitter has to send again, so it cannot keep a hash of it,
and by default it is kept with the stream, in clear text (`EASYSSF_STREAM.REQUEST` in a database).
An `SsfSecretStore` keeps it somewhere else:

```java
SsfTransmitter.builder(settings, signer).secretStore(new SsfSecretStore() {
    public String store(Context context, String secret) {        // a stream is created or gets another header
        String path = "ssf/" + context.receiver() + "/" + context.streamId();
        vault.write(path, secret);
        return path;                                              // this is kept with the stream
    }
    public String resolve(Context context, String reference) {   // right before a push
        return vault.read(reference);
    }
    public void delete(Context context, String reference) {      // the stream is deleted or has no header any more
        vault.delete(reference);
    }
})
```

The stream holds the reference only, in memory and wherever it is stored, and
`SsfEventStream.pushAuthorizationHeader()` returns it. A push whose header cannot be resolved is
tried again like a push that failed, and is never sent without the header. A receiver that reads
its stream is shown neither the header nor the reference, as before. An `SsfSetDelivery` of the
application that pushes by itself resolves the reference with the same store.

### Authorizing a push

SSF knows one way to authorize a push: the `Authorization` header the receiver names for its
stream. An `SsfPushAuthorizer` on the pusher is handed the whole exchange and does whatever a
receiver needs beyond that:

```java
JdkSsfSetPusher pusher = new JdkSsfSetPusher();
pusher.setAuthorizer((request, context, client) -> {
    // the request has no authorization yet; context names the stream, its receiver with its
    // registration, and the header the receiver asked for
    SsfHttpResponse first = client.execute(request.withHeader("DPoP", proof(request, null)));
    String nonce = first.header("DPoP-Nonce");
    if (first.status() != 401 || nonce == null) {
        return first;
    }
    return client.execute(request.withHeader("DPoP", proof(request, nonce)));   // send again
});
SsfTransmitter.builder(settings, signer).pusher(pusher)
```

The authorizer may add headers, send again when the first answer asks for something, or send with
another client, one that presents a client certificate for this receiver. A certificate for all
receivers needs no authorizer: `new JdkSsfSetPusher(httpClient)` takes a client with that
`SSLContext`. The transmitter judges the push by the answer the authorizer returns, and an
`IOException` it throws is a push that failed and is tried again. `SsfPushAuthorizer.header()` is
the default and sends the header of the stream. A pusher of the application gets the same context
with `push(endpoint, encodedSet, context)`; one that implements the method with three arguments
only is handed the header as before. The library ships no DPoP and no certificate per receiver.

## Streams of a receiver

A receiver has one stream. A transmitter may give a receiver several (SSF 1.0, section 8.1.1.1),
and with `streamPerDeliveryMethod(true)` in its settings this one gives it two: one that is pushed
to and one it polls. What has to arrive at once is pushed; the rest is fetched at the pace of the
receiver.

The two streams deliver different event types. Each stream gets a SET of its own for an event,
with a `jti` of its own, so an event type that both delivered would reach the receiver twice and
its de-duplication by `jti` would not notice. A second stream with the delivery method of the
first, or with an event type the first delivers, is answered with 409, and so is an update that
would make a stream one of the two. Everything else is per stream as before: status, subjects,
verification, and what waits in the outbox.

An event type can move from one stream to the other. The receiver updates the stream that is to
deliver it from now on and names the type in its `events_requested`; the transmitter takes it out
of the `events_delivered` of the other stream in the same step, so that the type is never
delivered by both and never by neither. `events_requested` of the other stream stays what the
receiver asked for, as SSF 1.0, section 8.1.1 keeps the two apart. A type both streams asked for
from the start stays with the stream that had it; a type a stream gives up, or that a deleted
stream delivered, goes to the other stream if that one asked for it. SETs of the type that wait in
the outbox are delivered the way they were queued: what waits to be polled is still polled.

Creating, changing and deleting a stream, and changing its status, happen under the
`SsfTransmitterLock` of the transmitter, one at a time per issuer. With the lock of
[`easyssf-transmitter-jdbc`](../easyssf-transmitter-jdbc) that holds across nodes: two nodes that
are asked for a stream of one receiver at the same instant create one, and the other request is
answered with 409.

A receiver may ask for a verification of a stream once in `minVerificationInterval`, a minute by
default. The stream configuration shows the receiver that interval as `min_verification_interval`.
A request that comes sooner is answered with 429 and `Retry-After` (SSF 1.0, sections 8.1.1 and
8.1.4.2). A verification the application sends by itself is not counted. `Duration.ZERO` takes the
limit away, and the registration of a receiver may give it an interval of its own.

A stream is enabled when it was created, so it delivers from the start. `defaultStreamStatus` in
the registration of a receiver says otherwise for that receiver: `PAUSED` where a new stream is
looked at before it is delivered to and what is published meanwhile is to be kept, `DISABLED`
where it is not (SSF 1.0, section 8.1.2). The application enables such a stream
through `streamAdministrationService()`; the receiver reads the status at the status endpoint and
may change it as well.

With `verifyStreamAfterCreation(true)` in the settings, or in the registration of one receiver, a
stream gets a verification event when it was created: nobody asked for it, so it has no `state`
(SSF 1.0, section 8.1.4), and it does not count for the interval. Some receivers wait for that
event before they take a stream as working and never ask for one themselves, Apple Business
Manager among them. A pushed stream gets it after `verifyStreamAfterCreationDelay`, a second and
a half by default, so that it does not arrive before the answer that tells the receiver its
stream; a polled stream has it from the start. An event published for the stream within that
time is pushed first.

A verification event follows the status of the stream like any other event: SSF 1.0, section
8.1.2 says a paused or disabled stream transmits no events and exempts none, and the conformance
suite tests exactly that with a verification event. The one for a paused stream waits until the
stream is enabled; a request for a disabled stream is answered 204, does nothing and is not
counted for the interval.

A transmitter and a receiver may agree otherwise before the receiver creates its stream. With
`verificationRegardlessOfStatus(true)` in the registration of that receiver, a verification event
is sent to its paused and its disabled stream too. Keycloak does the same, going by section 8.1.4,
which lets a transmitter send one at any time. The setting is per receiver and not for the
transmitter, so that the others are served to the letter. The suite's tests of paused and
disabled streams do not pass for a receiver that has it.

### Receivers that went quiet

With `inactivityTimeout` in the settings a stream tells its receiver how long it may stay away
(`inactivity_timeout`, SSF 1.0, section 8.1.1), and the transmitter acts when the receiver stays
away that long: it pauses the stream, which is the default, or disables or deletes it
(`inactivityAction`). Activity is a request of the receiver for the stream: a poll, or a call to
the stream management API, which is what a receiver of a pushed stream has. A receiver whose
stream was paused or disabled learns of it through a stream updated event, and enables the stream
again itself; there is no event for a deleted stream. The registration of a receiver may name a
timeout of its own (`inactivityTimeout` there, `Duration.ZERO` for none), also for a transmitter
that has none for all receivers. In either case the transmitter's `inactivityAction` decides what
happens to the stream.

When a receiver was last seen is kept at the stream (`SsfStreamMetadata.lastActivityAt`), written
at most once in a tenth of the timeout, so that a receiver that polls every second does not make
the store write every second. A stream therefore expires up to a tenth of the timeout late.
Every node looks for quiet streams by itself, every tenth of the timeout and once a minute at
least; `streamAdministrationService().expireInactiveStreams()` does it on demand. Without a
timeout, which is the default, nothing is noted and nothing expires.

## Subjects as a receiver knows them

The application publishes an event about a subject as it knows it. An `SsfSubjectMapper` says
what that subject is for the receiver of a stream, for every SET:

```java
SsfSubjectMapper pairwise = new SsfSubjectMapper() {
    public Map<String, Object> toReceiver(SsfEventMappingContext context, SsfSubject subject) {
        String client = context.clientId().orElse(context.receiver());
        return Map.of("format", "iss_sub", "iss", issuer, "sub", pairwiseId(client, subject));
    }

    public Map<String, Object> fromReceiver(SsfEventMappingContext context, Map<String, Object> subject) {
        return localSubject(context.clientId().orElse(context.receiver()), subject);   // null: not one of its own
    }
};
SsfTransmitter transmitter = SsfTransmitter.builder(settings, signer).subjectMapper(pairwise).build();
```

That is the place for pairwise subject identifiers (OpenID Connect Core 1.0, section 8.1), for a
receiver that knows users by email address while the application knows them by id, and for
leaving a member of a complex subject out. When `toReceiver` returns nothing, the receiver gets no
SET for the event. `fromReceiver` is the way back for the subjects a receiver adds to and removes
from its stream (SSF 1.0, section 8.1.3). They are stored as the application knows them, which is
how they are matched with what it publishes. A subject `fromReceiver` does not map is answered
with 404. The default hands every subject on as it is.

The `SsfEventMappingContext` tells a mapper for whom it maps: the stream, the name of the
receiver, its registration with the attributes the application keeps there, and the event type.
An identity provider that gives its clients pairwise identifiers takes `clientId()`, the OAuth 2.0
client the receiver is, and computes the identifier as it does for the ID tokens of that client.
The receiver then finds in its SETs the `sub` it knows from signing in.

The subject mapper is asked for the subject of the SET. The rest of what the payload of an event
says belongs to the `SsfEventMapper`. It gets the same context and maps a subject in the payload
with `context.toReceiver(...)`, so that it comes out as the identifier the receiver finds in
`sub_id`:

```java
SsfEventMapper actor = (context, payload) -> {
    if (!(payload.get("actor") instanceof Map<?, ?> named)) {
        return payload;
    }
    Map<String, Object> mapped = new LinkedHashMap<>(payload);
    mapped.put("actor", context.toReceiver(SsfSubject.from(named)));
    return mapped;
};
SsfTransmitter.builder(settings, signer).subjectMapper(pairwise).eventMapper(actor).build();
```

Only the application knows which members of which event name a subject, and events of the
application may carry anything. So nothing in a payload is mapped unless an event mapper does it.

A SCIM Event is the case to think of: it carries the resource in `data` (RFC 9967, section 2.2),
which repeats who the subject is, with its `id` and its `externalId`. An `externalId` is the
identifier of one provisioning client (RFC 7643, section 3.1), so an application whose subject
mapper keeps it from a second receiver keeps it out of `data` as well, with a mapper of its own:

```java
SsfEventMapper withoutForeignExternalId = (context, payload) -> {
    Map<String, Object> forReceiver = context.toReceiver(context.subject());
    if (!(payload.get("data") instanceof Map<?, ?> resource) || forReceiver.containsKey("externalId")) {
        return payload;
    }
    Map<String, Object> data = new LinkedHashMap<>((Map<String, Object>) resource);
    data.remove("externalId");
    Map<String, Object> mapped = new LinkedHashMap<>(payload);
    mapped.put("data", data);
    return mapped;
};
SsfTransmitter.builder(settings, signer)
    .subjectMapper(perReceiver)
    .eventMapper(withoutForeignExternalId.andThen(actor))
    .build();
```

Mappers are chained with `andThen`: each gets what the one before made of the payload, and when
one of them keeps an event from a receiver, that receiver does not get it.

A mapper returns another map and leaves the one it was given alone, as every stream gets the
same; `null` means no SET for that receiver. The events about a stream itself, verification and
stream updated, are not mapped.

## Publishing an event more than once

`publish(event, subject)` makes a new SET every time. The code that publishes may run twice: a
handler that is called again, a job that is repeated, an application that passes on the events it
receives. `publish(event, subject, idempotencyKey)` takes a key that names what happened:

```java
transmitter.publish(event, subject, eventContext.idempotencyKey());   // passing on a SET that was received
transmitter.publish(event, subject, "logout-" + sessionId);
```

The SET of a stream gets a `jti` made of the key, the event type and the stream, so the same event
is the same SET every time. The outbox takes it once for as long as it keeps the entry, an hour
after delivery by default (`deliveredRetention`). A receiver that is handed it again after that
is handed a SET it had before, which a transmitter may do (RFC 8935, section 2) and which the
receiver recognises by the `jti`. A stream that has the SET is passed over by the second call:
nothing is signed for it, and it counts in `easyssf.transmitter.events.suppressed` with the reason
`duplicate`, not in `easyssf.transmitter.events` again. Only two calls at the very same moment
both sign; the outbox keeps one of the two and the other counts as `duplicate` all the same. An
`SsfSetDelivery` that is no outbox reports whether it has a SET through `hasTaken(stream, jti)`,
and whether it took one through what `deliver` returns; one that does not remember is handed the
SET again. A stream that is created between the two calls gets the SET with the second. The `jti`
is the SHA-256 of the three in hexadecimal and reveals nothing of the key.

One occurrence may cause events of several types: a workload is disabled and its credentials are
revoked with it. Such an occurrence gives their SETs one `txn` (RFC 8417, section 2.2), so that a
receiver sees that they belong together. `publish` makes a `txn` for each event; a
`SsfPublication` names the `txn` to use, and may carry the idempotency key as well:

```java
transmitter.publish(SsfPublication.builder(event, subject).transactionId(txn).idempotencyKey(key).build());
```

### What a publication guarantees

A SET the delivery has taken for a stream is published, stream by stream: `publish` does not take
it back and does not fail for what comes after. An event for several streams is not published to
all or none; publishing it again under its idempotency key reaches the streams that were missed
and passes over the ones that have it.

A SET is queued by what its stream was when the event was published: held for a paused stream, due
for an enabled one. If the status of the stream changes in that moment, the publisher looks at the
stream again under the lock the streams are changed under and has the delivery put right what
waits. If it cannot have that lock within two seconds, cannot read the stream, or is interrupted,
it returns all the same and a thread of the dispatcher (`SsfTransmitterThreads.streamReconciler`)
tries until it has done it. A transmitter that starts does the same for all its streams
(`SsfEventDispatcher.reconcileStreams`), to cover what a node left behind that stopped in between.
Until then a SET may wait as the stream was: held though the stream is enabled, or queued though
it is disabled.

A disabled stream keeps nothing for later (SSF 1.0, section 8.1.2), not even a SET queued by a
publisher that read the stream before it was disabled. A stream counts how often it was disabled
(`SsfStreamMetadata.generation()`), and a SET is queued with the generation of the stream its
publisher read. A stream that leaves the status disabled drops what waits for it, and a SET of an
earlier generation that turns up after that is not pushed and not handed out to a poll, but
dropped. That does not apply to the events that go out whatever the status is, see below. A
`SsfSetDelivery` of the application is not given the generation.

An event that is published in a transaction is there for others when the transaction has
committed, and its stream is looked at again then, by that thread. For that, give the transmitter
`afterCommit(...)`, an `Executor` that runs a task after the commit of the calling thread's
transaction and at once where there is none. The Spring Boot starter does. Without it the look
happens inside the transaction, where a change of the stream that another transaction made may
not be seen, and a SET may stay held until the status of its stream changes again or the
transmitter starts.

## Administering streams

`streamManagementService()` has what a receiver does with its own stream, behind the endpoints.
`streamAdministrationService()` has what the application does with the streams of all receivers:
`getEventStreams()`, `updateStatus(streamId, status, reason)`, `deleteStream(streamId)` and
`sendVerification(streamId)`. When the transmitter changes a status by itself, it tells the
receiver with a stream updated event (SSF 1.0, section 8.1.5). That event goes out whatever the
status is: a paused stream gets it while everything else is held, a disabled stream gets it and
nothing else, pushed or with its next poll. A receiver that changes its status itself gets no
such event.

The receiver may change the status as well (SSF 1.0, section 8.1.2.2): a stream the
application paused or disabled can be enabled by its receiver. An application that has to keep a
receiver out takes its access away or deletes its registration.

## The outbox for operators

`outboxAdministration()` shows the outbox of the transmitter: `counts(kind)`, `deadLetters(kind,
limit)` with the error of the last attempt of each, `retry(kind, ids)` to queue entries anew with
all their attempts (what is pushed goes out at once), and `delete(kind, ids)`. An entry is a
signed SET and may hold personal data; `toString()` of an entry leaves the SET out.

## Who may operate the transmitter

What a receiver may do with its stream is decided by its `SsfReceiverAuthenticator`. The services
the application operates the transmitter with, `streamAdministrationService()` and
`outboxAdministration()`, ask an `SsfTransmitterAuthorizer` before they do or return anything:

```java
SsfTransmitter.builder(settings, signer)
    .authorizer((operation, context) -> {
        // context: the issuer, and the receiver and the stream where the operation is about one
        if (!currentUser().may(operation.value(), context.issuer())) {
            throw new SsfAccessDeniedException(operation, "not for you: " + operation.value());
        }
    })
    .build();
```

| Operation | `value()` | Asked for |
|---|---|---|
| `STREAM_READ` | `stream:read` | `getEventStreams`, `findEventStream` |
| `STREAM_STATUS` | `stream:status` | `updateStatus` |
| `STREAM_DELETE` | `stream:delete` | `deleteStream` |
| `STREAM_VERIFY` | `stream:verify` | `sendVerification` |
| `STREAM_EXPIRE` | `stream:expire` | `expireInactiveStreams`, when the application calls it |
| `OUTBOX_READ` | `outbox:read` | `counts`, `entries`, `deadLetters`, `entry` |
| `OUTBOX_RETRY` | `outbox:retry` | `retry` |
| `OUTBOX_DELETE` | `outbox:delete` | `delete` |

The authorizer is not handed the caller. A security framework knows who calls, and an authorizer
for it reads the caller from where the framework keeps it and maps the operation to what the
framework checks, an authority or a permission. It may throw what its framework throws, so that
a request is answered as for every other check of the application. By default everything is
allowed.

Not asked: what a receiver does through the endpoints, publishing an event, and what the
transmitter does by itself, such as the check for receivers that went quiet. Code of the
application that runs without a user, such as a scheduled job, declares that with `asSystem`:

```java
SsfTransmitterAuthorizer.asSystem(() -> transmitter.streamAdministrationService().deleteStream(streamId));
```

That holds for the thread it runs on. The stores are not behind the authorizer: whoever has the
`SsfStreamStore` or the `SsfOutboxStore` reaches everything.

## Tracing

An event leaves the thread that publishes it: its SETs wait in the outbox and are pushed later,
perhaps by another node. `SsfTransmitterObservations` lets a tracer follow it all the same. The
transmitter calls it at three points, and it knows no tracing library:

| Method | When | What a tracer makes of it |
|---|---|---|
| `publish(publication, action)` | around `publish`: finding the streams, signing and queueing | a span |
| `queued(set, store)` | around the queueing of each SET, on the publishing thread | a span of kind producer; it hands `store` its trace context as a small map (`traceparent`, `tracestate`) and learns whether the SET was queued or the stream had it already (`outcome` `queued` or `duplicate`) |
| `push(set, carried, action, outcome)` | around each push, on the pushing thread | a span of kind consumer, with what `queued` handed on as its parent |

The transmitter keeps the map with the SET (`{"trace":{...}}` in `EASYSSF_OUTBOX.METADATA`) and hands
it back with every push, so a push that is retried an hour later on another node belongs to the
trace of its publication.

```java
SsfTransmitter.builder(settings, signer)
    .observations(new MicrometerSsfTransmitterObservations(observationRegistry))
```

`MicrometerSsfTransmitterObservations` does this with the Observation API of Micrometer: the
observations `easyssf.transmitter.publish`, `easyssf.transmitter.enqueue` and
`easyssf.transmitter.deliver`, with `event`, `receiver` and, for a push, `outcome` as key values of
low cardinality, and the issuer, the stream and the `jti` as ones of high cardinality. An
integration that traces with OpenTelemetry directly implements the three methods itself.

A receiver learns nothing of a trace unless its registration says `tracePropagation(true)`. Then
the transmitter calls `send(set, exchange)` around the request of each push. A tracer makes a span
of kind client of it (`easyssf.transmitter.send`), and the headers it hands out are on the
request: `traceparent` and `tracestate`, so that what the receiver does with the SET shows in the
trace of its publication. The setting is for receivers of the same organisation; anyone else
learns the trace identifiers of the transmitter by it. A pusher of the application finds the
headers in `SsfPushAuthorizer.Context.traceHeaders()`.

Not traced: a poll request, the requests of stream management, and a SET that is fetched by poll
after it was queued.

## Changing the signing key

A SET is signed when it is queued and may wait for days, and a receiver finds the key of a SET by
its `kid` in the JWK Set. So a key that no longer signs stays published until the SETs signed with
it are delivered or given up. `NimbusSsfSetSigner` signs with one key and publishes others:

```java
NimbusSsfSetSigner signer = new NimbusSsfSetSigner(current, JWSAlgorithm.RS256, List.of(next));
signer.rotate(next);            // next signs; current stays in the JWK Set
signer.retire(current.getKeyID());   // when its SETs are gone
```

`NimbusSsfSetSigner.of(jwkSet)` takes a set of keys in which the first private key signs. In that
form several instances get the same keys and change them together.

## Limits

- **One stream per receiver**, a second `POST` is answered with 409; or, with
  `SsfTransmitterSettings.streamPerDeliveryMethod`, one stream that is pushed to and one that is
  polled, see [Streams of a receiver](#streams-of-a-receiver). Not more than that.
- **Poll requests are answered at once.** `returnImmediately: false` does not make the
  transmitter hold a request until there is something to fetch, which RFC 8936, section 2.2
  allows.
- **Everything is in memory** unless the builder is given other stores: streams and undelivered
  SETs are gone with the process, and an event is not tied to the transaction that caused it.
  [`easyssf-transmitter-jdbc`](../easyssf-transmitter-jdbc) has the stores for a database.
- **A failed push is tried again by the clock, not by the order.** A SET that failed waits for
  its backoff while later SETs of the same stream are pushed, so SETs may arrive out of order
  after a failure. SSF gives no order to rely on; receivers go by `toe` and `iat`.
- **The push endpoint is a URL the receiver chooses** and the transmitter calls. Only https URLs
  are accepted, apart from the `http` URLs the next point is about. Unless the receiver is registered with `pushEndpointPatterns`, or the application
  sets an `SsfPushEndpointPolicy`, a receiver can make the transmitter send a request to any https
  host it can reach, see [Where the transmitter pushes](#where-the-transmitter-pushes).
- **No push without TLS, unless the settings name where.** `insecurePushEndpointPatterns` lists
  the `http` URLs the transmitter pushes to, none by default: `http://localhost:9001/ssf/*` for
  one receiver, `http://*` for any, for development (`SsfPushEndpointPatterns` has the forms). A
  receiver's own patterns still decide which of them that receiver may name.
- **https, but for a transmitter on the machine of a developer.** An issuer may be an `http` URL
  of a loopback address (`http://localhost:9000`). Such a transmitter publishes its endpoints
  with `http`. Where it pushes without TLS is a setting of its own, as above; its issuer does not
  decide that.
- **`authorization_header` of a push stream is write-only:** it is used for the pushes and not
  returned when the stream is read.
- Members the transmitter supplies (`iss`, `aud`, `events_supported`, `events_delivered`) are
  ignored on create and have to match on update and replace (SSF 1.0, sections 8.1.1.3 and
  8.1.1.4).
- Subject matching is simplified. A registration counts for an event when it is about the
  subject of the event, one of the members of a complex subject, or a complex subject made of
  some of its members. With `default_subjects` `NONE` a stream gets the events of the subjects
  its receiver added; with `ALL` it gets all but the ones its receiver removed (SSF 1.0, section
  7.1). The transmitter asks the subject store for exactly those subjects, so the store compares
  whole subjects and does no matching of its own.
  A transmitter that delivers the events of all subjects and has no use for the two endpoints
  leaves them out with `SsfTransmitterSettings.builder(issuer).subjectManagementEnabled(false)`: its
  metadata names neither, which the specification allows as both are optional, and a request to
  them is answered with 404. Subjects that were registered before stay in effect, and the
  application still adds and removes them itself, see
  [Administering streams](#administering-streams): with `default_subjects` `NONE` it is then the
  only one that says whose events a stream gets.
  A `SsfSubjectMatcher` says what else stands for a subject: it names the subjects a
  receiver may have registered that count for the subject of an event, and the transmitter asks
  the store for those as well, so a rule costs a look-up key and no comparison.
  `SsfSubjectMatcher.uriOrigin()` is the one for trust domains: a `uri` subject without a path
  stands for every `uri` subject under it, so a receiver that added `wimse://trust.example.com`
  gets the events about `wimse://trust.example.com/workload/payment`, and one that removed it gets
  none of them. The origin is the scheme and the authority, compared as they are written; a path
  prefix stands for nothing there, and a `uri` member of a complex subject is not looked at. An
  application writes its own for groups, tenants or path prefixes. None by default, as SSF 1.0
  does not know it.
- Whether a receiver may learn of a subject at all is not decided by the library: with `ALL`
  every stream gets the events of every subject unless an `SsfStreamEventFilter` says otherwise.
- The event is not checked against its subject: the application has to publish a subject that
  fits the event type and, for CAEP, one in `email` or `iss_sub` format if its receivers follow
  the interoperability profile.
- The `verified` member of an add-subject request is ignored.

## Tests

```sh
./mvnw -o -pl easyssf-transmitter -am test                 # everything but the conformance suite
./mvnw -o -pl easyssf-transmitter -am -Pconformance test   # the OpenID conformance suite, needs Docker
```

- `SsfSetRoundTripTests`: SETs of every family, built and signed here, verified by the
  `NimbusSsfSetVerifier` of the receiver.
- `SsfTransmitterEndpointsTests`, `SsfPushDeliveryTests`: the protocol without HTTP.
- `SsfTransmitterMetricsTests`: what is counted and timed.
- `SsfStreamRulesTests`: how often a receiver may ask for a verification, and the streams a
  receiver may have.
- `SsfStreamAdministrationTests`: what the application does with streams, and the stream updated
  event. `SsfSetSignerRotationTests`: a SET is verified with the key it names after the key
  changed. `SsfPackageDependencyTests`: the packages depend on each other one way.
- `SsfOutboxStoreContract` with `InMemorySsfOutboxStoreTests`, `SsfOutboxDrainerTests`,
  `SsfOutboxBackoffTests`: what every outbox store has to do, and claiming, retrying, putting off,
  giving up and tidying with a clock the test moves.
- `SsfStreamSubjectStoreTests`, `SsfSubjectExclusionTests`: which stream gets the events of which
  subject, where streams follow subjects and where they leave them out.
- `SsfStreamEventFilterTests`: what the application's filter keeps from a stream.
- `SsfReceiverAccessTests`, `SsfReceiverAuthenticatorTests`, `SsfReceiverRegistrationStoreTests`:
  what read access allows and what needs more, what a registered receiver may have, and where
  it may be pushed to.
- `IssuerSsfReceiverAuthenticatorTests`, `IntrospectionSsfReceiverAuthenticatorTests`
  (`auth.oauth2`): which access tokens of other authorization servers make a receiver, verified
  as JWTs or asked about at the introspection endpoint.
- `SsfLegacyProfileTests`: a receiver of the drafts and one of SSF 1.0 at the same transmitter.
- `SsfLocalTransmitterTests`: a transmitter with an http issuer on a loopback address.
- `SsfTransmittersTests`: three tenants that share their store and outbox, two by path and one by
  host, and what one of them must not see of another.
- `SsfTransmitterReceiverTests`: the receiver of `easyssf-receiver` registers its stream at the
  transmitter over https, has it verified and gets an event, polled and pushed.
- `org.easyssf.transmitter.conformance`: the transmitter plans of the
  [OpenID conformance suite](https://gitlab.com/openid/conformance-suite), which plays the
  receiver, through [`easyssf-test-conformance-transmitter`](../easyssf-test-conformance-transmitter),
  whose `AbstractTransmitterConformanceTest` any transmitter can extend. Four classes,
  one per plan and delivery method: `openid-ssf-transmitter-caep-test-plan` and
  `openid-ssf-transmitter-test-plan`, each polled and pushed, with a fixed access token
  (`ssf_auth_mode=static`). Tagged `conformance`, skipped by the normal build.
