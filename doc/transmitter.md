# The transmitter

A transmitter tells receivers what happened to the users, sessions and devices it knows: a
session was revoked, a credential changed, an account was disabled. This page explains what the
transmitter of easyssf does and how you use it. If SSF is new to you, read the
[concepts](overview.md) first. The reference is the
[README of `easyssf-transmitter`](../easyssf-transmitter/README.md).

> **Not released yet.** The transmitter is a proof of concept in this repository and is not on
> Maven Central. It is planned for release 0.11.0, and until then its API changes without notice.
> To try it, build the project and use the snapshot from your local Maven repository.

| Module | Use it when |
|---|---|
| `easyssf-transmitter` | you wire the transmitter into a framework yourself |
| `easyssf-transmitter-jdbc` | streams and undelivered events have to survive a restart, or several nodes share them |
| `easyssf-transmitter-spring-boot-starter` | your application is a Spring Boot application |

## What it does

- Publishes the transmitter metadata (SSF 1.0, section 7) and its JWK Set.
- Lets a receiver manage its stream (section 8.1): create, read, update, replace and delete it,
  read and set its status, add and remove subjects, and ask for a verification event.
- Takes events from your application, of any type: CAEP, RISC, SCIM Events, and your own.
- Signs one Security Event Token (SET, RFC 8417) per event and stream.
- Delivers it by push (RFC 8935) or lets the receiver poll for it (RFC 8936), with retries.

It brings no web framework. An integration serves its endpoints; the Spring Boot starter is one.

![Components of the transmitter: publish, signer, outbox, drainer and poll service, and the endpoints with authenticator and stream stores](img/ssf-transmitter-components.svg)

*Figure 2: Components of the transmitter.*

## A first transmitter with Spring Boot

Add the starter, give the transmitter an issuer, and name a receiver:

```xml
<dependency>
    <groupId>org.easyssf</groupId>
    <artifactId>easyssf-transmitter-spring-boot-starter</artifactId>
    <version>${easyssf.version}</version>
</dependency>
```

```yaml
easyssf:
  transmitter:
    issuer: https://idp.example
    events-supported: [CaepSessionRevoked, CaepCredentialChange]
    signing:
      jwk-location: file:/etc/idp/ssf-signing-key.json
    receivers:
      acme:
        access-token: ${ACME_SSF_TOKEN}
        audience: https://acme.example
```

Then publish an event where it happens in your application:

```java
@Service
class Sessions {

    private final SsfTransmitter transmitter;

    Sessions(SsfTransmitter transmitter) {
        this.transmitter = transmitter;
    }

    void revoke(String userId) {
        this.transmitter.publish(
                SsfCaepEvent.builder(SsfEventTypes.CAEP_SESSION_REVOKED).reasonAdmin("en", "Logged out").build(),
                SsfSubject.issSub("https://idp.example", userId));
    }

}
```

The receiver `acme` can now read `https://idp.example/.well-known/ssf-configuration`, create its
stream with its token, and it gets the events, pushed or polled. Without a signing key in the
configuration the transmitter generates one at startup, which is fine for a first try and not for
more: the key is gone with the process.

In plain Java you build the same thing with `SsfTransmitterSettings`, `SsfTransmitter.builder(...)`
and `SsfTransmitterEndpoints`, see
[Using it](../easyssf-transmitter/README.md#using-it).

## The endpoints

The endpoints are below the issuer, and the metadata says where they are, so a receiver needs
only the issuer.

| Endpoint | |
|---|---|
| `/.well-known/ssf-configuration` | transmitter metadata, public |
| `/jwks` | JWK Set, public |
| `/streams` | stream configuration |
| `/status` | stream status |
| `/subjects/add`, `/subjects/remove` | subjects of a stream |
| `/verify` | verification request |
| `/poll/{stream_id}` | poll delivery |

A page of another origin may read the two public documents (CORS), so that a client in a browser
can find a transmitter and verify a SET. Everything else needs a token and permits no request of
another origin.

## Who the receivers are

A transmitter has to know who is calling before it hands out events. There are two ways:

- **A fixed token per receiver**, as in the example above. Simple, and enough for a few receivers
  you configure by hand.
- **OAuth 2.0 access tokens.** The receivers are clients of an authorization server and call with
  its tokens, as JWTs or checked by token introspection. Tokens bound to a client certificate
  (RFC 8705) or a key (DPoP, RFC 9449) are accepted only from their holder.

A receiver has read access (`ssf.read`: read its stream and poll) or manage access (`ssf.manage`:
everything). An application that is a Spring Authorization Server becomes a transmitter with its
issuer alone, and its clients are the receivers. See
[Receivers that are OAuth 2.0 clients](../easyssf-transmitter/README.md#receivers-that-are-oauth-20-clients)
and
[With Spring Authorization Server](../easyssf-transmitter-spring-boot-starter/README.md#with-spring-authorization-server).

What the transmitter knows about a receiver beyond its credentials is its registration: which
events it may get, its audience, and where it may be pushed to. See
[Receiver registrations](../easyssf-transmitter/README.md#receiver-registrations).

## Publishing events

`publish(event, subject)` is the one call your application makes. The transmitter finds the
streams the event is for, signs a SET for each, and hands it to the delivery.

- **Which streams get an event.** A stream gets an event if it asked for the event type and
  follows the subject. With `default_subjects` `ALL` a stream follows every subject its receiver
  did not remove; with `NONE` only the ones its receiver added.
- **Publishing twice.** `publish(event, subject, idempotencyKey)` gives the same event the same
  `jti` every time, so a handler that runs twice does not send two SETs.
- **Events that belong together.** `SsfPublication` lets several events share a `txn`, for
  instance a workload that is disabled and its credential that is revoked with it.
- **Your own event types.** Register an event family with its event types and build the event
  with `SsfGenericEvent.builder(...)`. The
  [WISE example](../easyssf-transmitter-spring-boot-examples/README.md#workload-identity-events)
  does that for a profile that is still a draft.
- **Per receiver.** A subject mapper and an event mapper can give each receiver identifiers and a
  payload of its own, and a filter decides which receiver may learn of which subject at all.

See [Publishing an event more than once](../easyssf-transmitter/README.md#publishing-an-event-more-than-once)
and [Subjects as a receiver knows them](../easyssf-transmitter/README.md#subjects-as-a-receiver-knows-them).

## How a SET is delivered

A signed SET is written into an outbox, and delivery works from there. That is what makes delivery
survive a failed push or a restart.

| Status | Means |
|---|---|
| `PENDING` | waits to be pushed, or to be fetched with the next poll |
| `HELD` | its stream is paused; it becomes pending when the stream is enabled again |
| `DELIVERED` | the receiver accepted the push, or acknowledged the SET in a poll request |
| `DEAD_LETTER` | given up: the receiver refused it, every attempt failed, or it waited too long |

For a pushed stream a drainer sends one SET per request, in the order the SETs were queued unless
a push failed (see below). It runs when a SET is published and every five seconds. A push that fails is tried again after 1 s,
5 s, 30 s, 2 min, 10 min, 1 h, 6 h and 24 h, and the SET is given up after the ninth attempt. A
receiver that answers 429 or 503 with `Retry-After` is left alone until then. A receiver that
refuses a SET with 400 does not get it again.

Three things are worth knowing before you rely on it:

- **Delivery is at least once.** A node that dies between a push and recording it pushes the SET
  again later. Receivers ignore a `jti` they have seen.
- **Order is not guaranteed after a failure.** A SET that failed waits for its backoff while later
  SETs of the stream go out.
- **A paused stream holds its SETs, a disabled stream drops them.** That is what SSF 1.0 asks
  for (section 8.1.2). The stream updated event that tells the receiver of the status goes out
  whatever the status is.

See [Delivery](../easyssf-transmitter/README.md#delivery) and
[Limits](../easyssf-transmitter/README.md#limits).

## Where the transmitter pushes

A receiver chooses the URL its SETs are pushed to, and the transmitter calls it. That makes the
transmitter something a receiver can aim at other hosts, so it is restricted:

- Only `https` URLs are accepted. Pushing without TLS has to be named explicitly, for development.
- A receiver's registration can list the URL patterns it may use.
- `easyssf.transmitter.public-push-endpoints-only` refuses hosts that are, or lead to, a
  loopback, private or link-local address.
- An `SsfPushEndpointPolicy` of your application can add rules of its own.

See [Where the transmitter pushes](../easyssf-transmitter/README.md#where-the-transmitter-pushes).

## Keeping state in a database

By default everything is in memory: streams and undelivered SETs are gone with the process. With
`easyssf-transmitter-jdbc`, and in Spring Boot as soon as the application has a `JdbcTemplate`,
streams, their subjects and the outbox are tables in your database.

- **Restart and several nodes.** All nodes share the streams and deliver from one outbox. By
  default they take turns under a lock; with `outbox.parallel` each node delivers to streams of
  its own at the same time.
- **Events tied to your transaction.** If you publish inside a transaction, the event is queued
  if and only if your change is stored, and it is pushed right after the commit:

  ```java
  @Transactional
  public void disable(String userId) {
      users.disable(userId);
      transmitter.publish(SsfRiscEvent.builder(SsfEventTypes.RISC_ACCOUNT_DISABLED).build(), subjectOf(userId));
  }
  ```

- **Databases.** PostgreSQL, MySQL, MariaDB, Oracle Database and SQL Server have a schema script.
  The first three are tested with the database tests of the project, the other two by hand. The schema has
  numbered versions, which the transmitter applies or you run with your migration tool.

See the [README of `easyssf-transmitter-jdbc`](../easyssf-transmitter-jdbc/README.md), which also
says what waits for an open transaction on which database.

## Operating it

- **Streams.** Your application can list the streams of all receivers, change their status,
  delete them and send a verification event. A receiver whose status you change is told with a
  stream updated event.
- **Receivers that went quiet.** With an inactivity timeout the transmitter pauses, disables or
  deletes a stream whose receiver stayed away too long.
- **The outbox.** Counts, the dead letters with their last error, retry and delete. With the
  actuator there is an endpoint for it.
- **Metrics** with Micrometer: SETs made per stream, events a stream did not get and why, pushes
  and their duration, polls, dead letters, and a gauge of the outbox. A rising number of pending
  entries or any dead letter is what to put an alarm on.
- **Health.** The indicator `easyssfTransmitter` says whether the outbox can be read.
- **Signing keys.** A key that no longer signs stays published until the SETs signed with it are
  delivered or given up, so you rotate first and retire later.

See [Administering streams](../easyssf-transmitter/README.md#administering-streams),
[Who may operate the transmitter](../easyssf-transmitter/README.md#who-may-operate-the-transmitter),
[Changing the signing key](../easyssf-transmitter/README.md#changing-the-signing-key) and the
[settings of the transmitter](transmitter-settings.md).

## More than one transmitter

A transmitter is one issuer. An application with tenants has a transmitter for each, with its own
metadata, signing key and supported events, reached under a host or a path of its own. They can
share one database: every stored stream and SET names its issuer, so an event of one tenant never
reaches a stream of another. See
[Several transmitters, one per tenant](../easyssf-transmitter/README.md#several-transmitters-one-per-tenant).

## What it does not do

- A receiver has one stream, or one pushed and one polled if you allow that. Not more.
- Poll requests are answered at once. The transmitter does not hold a request until there is
  something to fetch.
- Whether a receiver may learn of a subject is not decided by the library. With `ALL` every
  stream gets the events of every subject unless your filter says otherwise.
- The event is not checked against its subject. Your application has to publish a subject that
  fits the event type.

[Limits](../easyssf-transmitter/README.md#limits) has the full list.

## Where to go next

- The [examples](../easyssf-transmitter-spring-boot-examples): a plain transmitter, an
  authorization server with a client that receives its events, an application that is receiver
  and transmitter at once, a transmitter per tenant, and the WISE profile.
- The [conformance tests](../easyssf-transmitter-spring-boot-conformance-tests): the transmitter
  plans of the OpenID conformance suite.
- The [receiver](receiver.md), for the other side.
