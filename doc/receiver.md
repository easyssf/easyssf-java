# The receiver

A receiver gets security events from a transmitter, such as an identity provider, and acts on
them: it ends a session, rejects a token, disables a user. This page explains what the receiver
of easyssf does and how you use it. If SSF is new to you, read the [concepts](overview.md) first. The details are in the
[README of the project](../README.md) and, for Spring Boot, in the
[README of the starter](../easyssf-receiver-spring-boot-starter/README.md).

| Module | Use it when |
|---|---|
| `easyssf-receiver` | you wire the receiver into a framework yourself |
| `easyssf-receiver-jdbc` | several instances share state, or state has to survive a restart |
| `easyssf-receiver-spring-boot-starter` | your application is a Spring Boot application |
| `easyssf-test` | you test your receiver |

For Quarkus there is the extension
[quarkus-openid-ssf](https://github.com/quarkiverse/quarkus-openid-ssf), which is built on
`easyssf-receiver`.

## What happens to an event

A transmitter sends each event as a Security Event Token (SET, RFC 8417), a signed JWT. The
receiver takes it through five steps:

1. **Delivery.** The transmitter pushes the SET to an endpoint of your application (RFC 8935), or
   your application polls the transmitter for it (RFC 8936).
2. **Verification.** The receiver checks the signature against the JWK Set of the transmitter,
   and `typ`, `iss`, `aud`, `jti`, `iat` and `events`. It finds the JWK Set through the metadata at
   `.well-known/ssf-configuration`.
3. **Policies.** If you configured any, the SET has to pass them too, for instance a maximum age.
4. **De-duplication.** A SET the receiver has handled before is skipped, by its issuer and `jti`.
5. **Handlers.** Every `SsfEventHandler` gets the verified events.

![Components of the receiver: push handler and poller, the processor with verifier, dedup store and event handlers, and the stream registrar with the token provider](img/ssf-receiver-components.svg)

*Figure 3: Components of the receiver.*

A SET that fails a check is answered with the error code of RFC 8935, section 2.4
(`invalid_request`, `invalid_key`, `invalid_issuer`, `invalid_audience`), and no handler sees it.

## A first receiver with Spring Boot

Add the starter, name the transmitter, and write a handler:

```xml
<dependency>
    <groupId>org.easyssf</groupId>
    <artifactId>easyssf-receiver-spring-boot-starter</artifactId>
    <version>0.9.0</version>
</dependency>
```

```yaml
easyssf:
  receiver:
    transmitter-issuer: https://idp.example/realms/demo
    expected-audience: https://my-app.example
    push:
      expected-auth-header: Bearer ${SSF_PUSH_SECRET}
```

```java
@Bean
SsfEventHandler securityEvents() {
    return (event) -> {
        if (event.hasEvent("CaepSessionRevoked")) {
            SsfSubject subject = event.subjectFor("CaepSessionRevoked");
            // end what you hold for subject.sessionId() or subject.subject()
        }
    };
}
```

The application now accepts SETs at `/ssf/push`. Create a stream at the transmitter that points
there and sends the `Authorization` header you configured, or let the application
[register the stream itself](#the-stream). The application starts even if the transmitter cannot
be reached: it fetches metadata and keys when the first SET arrives.

In plain Java you create the same parts yourself, see
[Assembling the receiver in plain Java](../README.md#assembling-the-receiver-in-plain-java).

## Reactions you do not have to write

Two reactions are common enough that the library has them, and the starter turns them on when
Spring Security is on the classpath:

- **Resource server.** Access tokens are rejected once their session or user was revoked by a
  CAEP `session-revoked` event.
- **OIDC client.** Local sessions are ended on `session-revoked`, and all sessions of a user on
  `credential-change`.

Which event does what is configuration. `easyssf.receiver.event-actions.<event>` maps an event
type to an action: `terminate-session`, `logout-user`, `require-authentication`, `log`, `ignore`,
or the name of an `SsfEventAction` bean of your application. A key that is no event type stops the
application at startup, so a typo does not go unnoticed. See
[Use case: resource server](../easyssf-receiver-spring-boot-starter/README.md#use-case-resource-server)
and [Use case: OIDC client](../easyssf-receiver-spring-boot-starter/README.md#use-case-oidc-client).

## Writing handlers

A handler is called for every verified SET. You can work with it at three levels:

- **The SET as it is.** `eventContext.hasEvent(...)`, `subjectFor(...)` and `eventFor(...)` give you
  the subject and the payload as a map. Aliases such as `CaepSessionRevoked` and the full event
  type URIs both work.
- **Typed events.** `SsfEventHandler.forEvents(SsfCaepEvent.class, ...)` hands you the events of
  one family with an accessor for each claim.
- **A method per event.** Extend `SsfCaepEventHandler`, `SsfRiscEventHandler` or
  `SsfScimEventHandler` and override `onSessionRevoked`, `onAccountDisabled`, `onCreate` and so
  on.

One rule applies to all of them: **a SET is handled at least once, not exactly once.** If a
handler throws, the SET is not acknowledged and the transmitter delivers it again, and then all
handlers run again. Write handlers so that a second run does no harm, and use
`eventContext.idempotencyKey()` as the key for side effects outside the receiver, such as a
database row or an email.

[Handling events yourself](../README.md#handling-events-yourself) has the examples, the subject
formats and how to register event types of your own.

## Push or poll

| | Push | Poll |
|---|---|---|
| Who connects | the transmitter calls your application | your application calls the transmitter |
| You need | an endpoint the transmitter can reach | an access token for the transmitter |
| Latency | as fast as the transmitter sends | the poll interval, or long polling |

Push is the default. With `easyssf.receiver.delivery-method=poll` the application has no push
endpoint and the `SsfPoller` fetches the SETs instead. It acknowledges what it handled with the
next request and reports what it refused, so the transmitter does not deliver those again. See
[Push endpoint](../easyssf-receiver-spring-boot-starter/README.md#push-endpoint) and
[POLL delivery](../easyssf-receiver-spring-boot-starter/README.md#poll-delivery).

## The stream

A stream is the agreement between a transmitter and a receiver: which events, delivered how, to
where. Someone has to create it.

- **At the transmitter**, in its administration console or by its administrator. This is the
  default (`stream.management=transmitter`). If you configure `stream.id`, the application looks
  the stream up at startup to learn its audience and poll endpoint.
- **By the application** (`stream.management=receiver`). At startup it looks for its stream,
  creates it if there is none and updates it if what you configured changed. `SsfStreamClient`
  offers the same operations to your code, including adding and removing subjects and asking for
  a verification event.

Managing a stream and polling need an access token for the transmitter. The receiver gets one
with the client credentials grant, authenticating with a secret, `private_key_jwt`, a client
assertion of the platform, or mutual TLS. See
[Stream management](../easyssf-receiver-spring-boot-starter/README.md#stream-management) and
[Calling the transmitter](../easyssf-receiver-spring-boot-starter/README.md#calling-the-transmitter).

## Strict by default

The receiver sits in the authentication path of your application, so it refuses what the
specifications forbid and tolerates deviations only when you ask for it.

- **Subject format.** SSF 1.0 requires the top-level `sub_id`. For a transmitter that follows an
  earlier draft, set `set-validation.subject-compatibility=legacy`.
- **Age.** `set-validation.max-age` refuses a SET that was issued too long ago, and
  `set-validation.event-max-age.<event>` sets a limit for one event type, one family or one
  namespace. Without them a SET of any age is accepted.
- **Where the receiver calls.** The issuer and the endpoints of the metadata have to be `https`,
  except on loopback addresses. A development setup can relax that explicitly.
- **Who is responsible for a subject.** The built-in reactions only act on sessions and tokens of
  the issuer the transmitter is responsible for, see
  [the explanation in the README](../README.md#assembling-the-receiver-in-plain-java).

## State, and running several instances

The receiver remembers three things: which SETs it has handled, which sessions and subjects were
revoked, and which acknowledgements a polling receiver still owes its transmitter. By default
that is in memory, so it is lost on restart and not shared.

With a `JdbcTemplate` in the application the starter keeps that state in the database instead,
without further configuration, and all instances share it. The stores are plain SQL and run on
PostgreSQL, MySQL, MariaDB, Oracle Database, SQL Server and H2. The schema has numbered
versions; you can let the receiver apply them or run the scripts with your migration tool. See
[Keeping state in the database](../easyssf-receiver-spring-boot-starter/README.md#keeping-state-in-the-database)
and [Sizing](../easyssf-receiver-spring-boot-starter/README.md#sizing).

## More than one transmitter

An application can receive from several transmitters, for instance the identity providers of its
tenants. Each has its own issuer, keys, stream and, if you want, its own push endpoint. A SET is
accepted only by the transmitter it was issued by, and an event acts only on the sessions and
tokens that transmitter is responsible for. See
[Several transmitters](../easyssf-receiver-spring-boot-starter/README.md#several-transmitters).

## Operating it

- **Metrics** with Micrometer: SETs by outcome (handled, duplicate, invalid, failed, ...), events
  by type, the duration of polls, and the acknowledgements that wait for the next poll.
- **Health**: the indicator `easyssf` for the actuator. It says whether the transmitter was
  reached, whether the stream is registered and whether the last poll succeeded, without calling
  the transmitter for it.
- **Logging**: one line per event, named by its alias, for example
  `CaepSessionRevoked: terminated 2 session(s) of ...`.

See [Metrics](../easyssf-receiver-spring-boot-starter/README.md#metrics) and
[Health](../easyssf-receiver-spring-boot-starter/README.md#health), and the
[settings of the receiver](receiver-settings.md) for every property with its default.

## Testing your receiver

`easyssf-test` has `TestTransmitter`, a transmitter that runs inside your test. It signs SETs,
serves metadata and keys, hands out access tokens and emulates the stream management and poll
endpoints. You point your receiver at it, sign a SET and check what your application did. It can
also simulate an outage and show what a polling receiver acknowledged. See
[Testing your receiver](../README.md#testing-your-receiver).

## Where to go next

- The [examples](../easyssf-receiver-spring-boot-examples): a resource server and an OIDC client
  against Keycloak, and SCIM provisioning.
- [Keycloak](../README.md#keycloak): what to know about its SSF transmitter.
- [SCIM Events](../README.md#scim-events): provisioning changes as events.
- The [transmitter](transmitter.md), if your application also sends events.
