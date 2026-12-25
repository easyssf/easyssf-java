# easyssf-transmitter

A minimal SSF transmitter, for [#55](https://github.com/easyssf/easyssf-java/issues/55). It is a
proof of concept and **not published**: its purpose is to use the types of `easyssf-core` from the
producing side before easyssf 1.0 fixes them, and to be something the receiver can be tested
against without Keycloak. Transmitter support proper comes after 1.0.

What it does:

- publishes the transmitter metadata (SSF 1.0, section 7) and its JWK Set;
- lets a receiver create, read, update, replace and delete its stream, read and set its status,
  add and remove subjects, and ask for a verification event (section 8.1);
- signs one SET per event and stream (RFC 8417) and delivers it **polled** (RFC 8936) or
  **pushed** (RFC 8935);
- takes events of any type from the application: CAEP, RISC and SCIM Events, and with
  `SsfGenericEvent` the application's own (`publish(SsfEvent, SsfSubject)`).

What it leaves out on purpose: a database, retries with backoff, several streams per receiver,
receiver authentication beyond one fixed token, a web framework. See [Limits](#limits).

## Using it

```java
SsfTransmitterSettings settings = SsfTransmitterSettings.builder("https://idp.example")
    .eventsSupported("CaepSessionRevoked", "CaepCredentialChange")
    .build();
SsfTransmitter transmitter = SsfTransmitter.builder(settings, NimbusSsfSetSigner.generate()).build();
SsfTransmitterEndpoints endpoints = new SsfTransmitterEndpoints(transmitter,
        new FixedTokenSsfReceiverAuthenticator("receiver", accessToken));

// when a session ends
transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", Map.of("reason_admin", Map.of("en", "Logged out"))),
        SsfSubject.from(SsfSubjectIdentifiers.issSub("https://idp.example", userId)));
```

`SsfTransmitterSettings` is what makes one transmitter differ from another: its issuer, the events
it supports, the delivery methods it offers, which subjects a stream gets by default, the audience
of its SETs. Both the metadata it publishes and how it behaves follow from them. What a transmitter
works with (stores, queue, pusher, executor, clock) is given to its builder; a transmitter does not
change once it is built.

`SsfTransmitterEndpoints.handle` takes a request (method, URL, `Authorization`, body) and
returns status, headers and body; whatever serves HTTP hands it every request below the issuer and
the one for `/.well-known/ssf-configuration`, or asks `handles(url)` whether a request is one for
a transmitter at all. `TestTransmitterServer` in the tests does that with the HTTP server of the
JDK, and [`easyssf-transmitter-spring-boot-starter`](../easyssf-transmitter-spring-boot-starter)
with Spring MVC, from properties.

| Endpoint, below the issuer | |
|---|---|
| `/.well-known/ssf-configuration` (before the path of the issuer) | transmitter metadata |
| `/jwks` | JWK Set |
| `/streams` | stream configuration: `POST`, `GET`, `PATCH`, `PUT`, `DELETE` |
| `/status` | stream status: `GET`, `POST` |
| `/subjects:add`, `/subjects:remove` | subjects of a stream |
| `/verify` | verification request |
| `/poll/{stream_id}` | poll delivery |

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
        .eventQueue(eventQueue)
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
  `SsfTransmitterRegistrar`: for many tenants, or tenants that come and go, a resolver that finds
  the transmitter with an issuer when it is asked for, from a database for example.
- The transmitters may share one stream store, one queue and one pusher. Every operation of
  `SsfStreamStore` and `SsfEventQueue` names the issuer, and a stream identifier is unique for
  its issuer only: an event published for one tenant does not reach the streams of another, and a
  receiver of one tenant cannot read a stream of another by its identifier.
- `SsfReceiverAuthenticator` is asked with the issuer that is called: a token for one tenant is
  not a token for another, and a receiver name is unique for one transmitter only.
- Transmitters are registered and unregistered while the application runs. One that leaves
  deletes its streams first, `streamManagementService().deleteStreams()`, so that nothing of it stays in
  the shared stores.

## The parts

| Part | Does | Replace it to |
|---|---|---|
| `SsfTransmitter` | One issuer: its settings, metadata and keys, and `publish` | |
| `SsfStreamReaderService`, `SsfStreamManagementService`, one default implementation | The operations of the stream management API without HTTP: reading configuration and status, and everything that changes a stream | |
| `SsfPollService`, default implementation | Answers the poll requests of receivers from the queue, at once | hold requests (long polling), count what is fetched |
| `SsfEventDispatcher` | Gets an event to the streams it is for: which streams, a signed SET for each, into the queue, start of the push | |
| `SsfTransmitterSettings` | Issuer, supported events, delivery methods, default subjects, audience: what differs between tenants | |
| `SsfTransmitterMetadataProvider`, default implementation | Makes the metadata out of the settings and says where the endpoints are; stateless | publish other endpoint locations or more members |
| `SseTransmitterMetadataProvider`, default implementation | Makes the metadata of the legacy profile out of the one above | |
| `SsfReceiverRegistration`, `SsfReceiverRegistrationStore`, in memory | What the transmitter knows of a receiver: its client, what it may get, where it may be pushed to, its profile, and attributes of the application; found by name and by client | keep the receivers in a database |
| `SsfSetSigner`, `NimbusSsfSetSigner` | Signs SETs, publishes the keys | sign in a KMS or HSM |
| `SsfSetFactory` | The claims of a SET, in the shape of the profile of its receiver | |
| `SsfStreamStore`, in memory | Streams with their status, when they were created and changed, and attributes of the application, by issuer | keep streams in a database |
| `SsfStreamSubjectStore`, in memory | Which stream follows or leaves out which subject, asked from the subject | keep thousands of registrations in a database, or at the user as an identity provider does |
| `SsfStreamEventFilter`, accepts all | Whether an event about a subject is one for a stream at all | say which receiver may learn of which subject |
| `SsfEventQueue`, in memory | The SETs of each stream that wait for delivery, by issuer | a transactional outbox |
| `SsfSetPusher`, `JdkSsfSetPusher` (`delivery.push`) | One RFC 8935 request | use another HTTP client, trust other certificates |
| `SsfReceiverAuthenticator`, fixed token, `anyOf` for several, `forIssuer` for the receivers of one tenant | Tells which receiver is calling which transmitter and what it may do there (`SsfReceiverAccess`), from the request: method, URL, headers, client certificate | validate OAuth 2.0 access tokens, also ones bound to a certificate or a key |
| `SsfTransmitterEndpoints` | Maps HTTP requests onto the transmitters | |

## What a receiver may do

An authenticator says who is calling and with what access (CAEP Interoperability Profile 1.0,
section 2.7): `READ` (`ssf.read`) for reading the configuration and the status of its streams and
for polling them, `MANAGE` (`ssf.manage`) for everything. A request that needs more is answered
with 403 and `insufficient_scope` (RFC 6750, section 3.1), credentials nobody knows with 401. A
receiver with a fixed token may do everything unless it is given `READ`. The profile does not
name the poll endpoint; it is open to `READ`.

## Receiver registrations

A receiver need not be registered: one that is not gets what the transmitter offers to everybody.
An `SsfReceiverRegistration` limits and describes one receiver of one transmitter:

| | |
|---|---|
| `clientId` | The OAuth 2.0 client the receiver is. What authenticates a request finds the registration from the client of an access token, `findByClientId`. |
| `events` | The event types it may get, out of the ones the transmitter supports: the `events_supported` of its streams. |
| `deliveryMethods` | The delivery methods it may ask for. |
| `pushEndpointPatterns` | Where the transmitter may push its SETs: exact URLs, or URLs with `*` at the end. Without them the transmitter pushes wherever the receiver says, to any https URL. |
| `audience` | The `aud` of its SETs. |
| `access` | The most it may do, whatever its credentials allow. |
| `profile` | The version of the protocol it speaks, see below. |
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

A SET stays in the queue of its stream until it is acknowledged: by the `ack` of a poll request, or
by the receiver accepting the push. A SET the receiver reports an error for (`setErrs`, or an error
response to a push) is logged and not sent again, as the receiver would refuse it again.

Push delivery sends one SET per request, in order, on a virtual thread. When the receiver cannot be
reached the SET stays queued and is tried again the next time something happens on the stream: an
event, a verification request, a change of its status or configuration. **There is no timer and no
backoff.** A receiver that was down gets what it missed with the next event, not before.

A paused stream keeps its events until it is enabled again; a disabled stream drops what waits and
what comes (SSF 1.0, section 8.1.2). Poll requests are answered at once, also with
`returnImmediately: false`.

## Limits

- **One stream per receiver.** A second `POST` is answered with 409.
- **Everything is in memory.** Streams and undelivered SETs are gone with the process, and an event
  is not tied to the transaction that caused it.
- **The push endpoint is a URL the receiver chooses** and the transmitter calls. Only https URLs
  are accepted. Unless the receiver is registered with `pushEndpointPatterns` there is no
  allow-list, and a receiver can make the transmitter send a request to any https host it can
  reach.
- **https, but for a transmitter on the machine of a developer.** An issuer may be an `http` URL
  of a loopback address (`http://localhost:9000`). Such a transmitter publishes its endpoints
  with `http` and pushes to `http` URLs of loopback addresses as well; a transmitter with an
  https issuer does neither.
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
  whole subjects and never matches.
- Whether a receiver may learn of a subject at all is not decided by the library: with `ALL`
  every stream gets the events of every subject unless an `SsfStreamEventFilter` says otherwise.
- The event is not checked against its subject: the application has to publish a subject that
  fits the event type and, for CAEP, one in `email` or `iss_sub` format if its receivers follow
  the interoperability profile.
- The `verified` member of an add-subject request is ignored.
- No `stream-updated` event: the transmitter never changes the status of a stream by itself.

## Tests

```sh
./mvnw -o -pl easyssf-transmitter -am test                 # everything but the conformance suite
./mvnw -o -pl easyssf-transmitter -am -Pconformance test   # the OpenID conformance suite, needs Docker
```

- `SsfSetRoundTripTests`: SETs of every family, built and signed here, verified by the
  `NimbusSsfSetVerifier` of the receiver.
- `SsfTransmitterEndpointsTests`, `SsfPushDeliveryTests`: the protocol without HTTP.
- `SsfStreamSubjectStoreTests`, `SsfSubjectExclusionTests`: which stream gets the events of which
  subject, where streams follow subjects and where they leave them out.
- `SsfStreamEventFilterTests`: what the application's filter keeps from a stream.
- `SsfReceiverAccessTests`, `SsfReceiverAuthenticatorTests`, `SsfReceiverRegistrationStoreTests`:
  what read access allows and what needs more, what a registered receiver may have, and where
  it may be pushed to.
- `SsfLegacyProfileTests`: a receiver of the drafts and one of SSF 1.0 at the same transmitter.
- `SsfLocalTransmitterTests`: a transmitter with an http issuer on a loopback address.
- `SsfTransmittersTests`: three tenants that share their store and queue, two by path and one by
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
