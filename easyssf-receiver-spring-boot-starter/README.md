# easyssf Spring Boot starter

The receiver of [easyssf](../README.md) for Spring Boot 4.2 (Spring Security 7.2, servlet stack):
configuration properties, auto-configuration, the push endpoint, and resource server and OIDC client
integrations that need no code of yours. This README is the reference of the starter; the
[root README](../README.md) describes what every integration shares: the events, the subjects, SCIM
Events, the test support.

```xml
<dependency>
    <groupId>org.easyssf</groupId>
    <artifactId>easyssf-receiver-spring-boot-starter</artifactId>
    <version>0.9.0</version>
</dependency>
```

Reacting to a security event is a bean and one property:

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

```yaml
easyssf:
  receiver:
    transmitter-issuer: https://idp.example/realms/demo   # required
    expected-audience: https://my-app.example             # or let the application register the stream
    push:
      expected-auth-header: Bearer ${SSF_PUSH_SECRET}     # recommended
```

Then create a stream with PUSH delivery at the transmitter that points to
`https://my-app.example/ssf/push` and sends the configured `Authorization` header, or let the
application [create the stream itself](#stream-management).

The application starts even if the transmitter is not reachable: metadata and keys are fetched when
the first SET arrives.

Resource servers and OIDC clients do not even need the bean: with Spring Security on the classpath,
access tokens of a revoked session are rejected and local sessions are ended as the events arrive.

- **Resource server**: rejects access tokens once their session (or user) was revoked by a CAEP
  `session-revoked` event.
- **OIDC client**: terminates local sessions on CAEP `session-revoked` (by `sid` or user) and
  `credential-change` (all sessions of the user).

The [examples](../easyssf-receiver-spring-boot-examples) contain a resource server, an OIDC client
and a SCIM provisioning application; the first two run against a Keycloak with a pre-configured
realm.

## Use case: resource server

With `spring-boot-starter-security-oauth2-resource-server` on the classpath, nothing else is needed:

| Event | Subject of the event | Effect |
|---|---|---|
| `session-revoked` | names a session (`complex` subject with a `session` member) | access tokens with that `sid` claim are rejected |
| `session-revoked` | names only a user (`iss_sub`) | access tokens with that `sub` claim issued up to the time of the event are rejected |

Rejected tokens get the usual `401` with `WWW-Authenticate: Bearer error="invalid_token"`.

How it works: `SsfTokenRevocationEventHandler` records revocations in the `SsfTokenRevocationStore`,
and `SsfRevokedTokenValidator` (an `OAuth2TokenValidator<Jwt>`) consults it for every request. Spring
Boot adds that validator to the `JwtDecoder` it auto-configures.

Things to know:

- **Custom `JwtDecoder`**: if you define your own `JwtDecoder` bean, add the `SsfRevokedTokenValidator`
  bean to its validators yourself.
- **Multiple instances**: a SET is pushed to one instance only. Without a database the revocations
  are kept in memory of that instance. If the application has a database they are kept there, see
  [Keeping state in the database](#keeping-state-in-the-database). For any other shared store
  (Redis, ...) provide a `SsfTokenRevocationStore` bean.
- **`easyssf.receiver.resource-server.revocation-ttl`** (default `24h`) must be at least the maximum
  lifetime of the tokens it guards. Revocations are forgotten after that time, so a revoked token
  whose revocation was forgotten before it expired is valid again.
- **Issuers**: a revocation applies to the tokens of one issuer: the `iss` of the event's `iss_sub`
  identifier, for a session the issuer of the user it belongs to, else the transmitter. It is matched
  against the `iss` claim of the access token. A transmitter only revokes tokens of the issuers it is
  responsible for, by default its own: if the transmitter is not the issuer of the tokens, list that
  issuer in `easyssf.receiver.subject-issuers` and have the transmitter name it in its events. An event
  that names another issuer is ignored with a warning.
- Opaque tokens are not covered, introspection already asks the authorization server.

## Use case: OIDC client

With `spring-boot-starter-security-oauth2-client` on the classpath and users logging in with
`oauth2Login()`, nothing else is needed:

| Event | Subject of the event | Effect |
|---|---|---|
| `session-revoked` | names a session | the local session whose ID token has that `sid` is invalidated |
| `session-revoked` | names only a user (`iss_sub` or `email`) | all local sessions of that user are invalidated |
| `credential-change` | names a user | all local sessions of that user are invalidated |

How it works: `HttpSessionSsfSessionTerminator` tracks the live `HttpSession`s of the servlet container
and invalidates those whose authenticated `OidcUser` matches the subject of the event (`sid`, `sub` +
`iss`, or `email`).

Things to know:

- **The client that manages the stream** is, as a rule, the client users log in as. Name its
  registration and the receiver takes the token endpoint, the client id and the secret from it:

  ```yaml
  easyssf:
    receiver:
      oauth2:
        client-registration: keycloak   # spring.security.oauth2.client.registration.keycloak
        scopes: ssf.read, ssf.manage    # its own: the scopes of the registration are for the login
  ```
- **Several instances**: the default only sees the container sessions of the instance that received
  the SET. If the application keeps its sessions with Spring Session, the starter terminates them in
  the store instead, for all instances, see [Sessions in Spring
  Session](#sessions-in-spring-session). For any other session store provide your own
  `SsfSessionTerminator` bean.
- **Many sessions**: an event that names a session, or a user by `iss_sub` or an opaque identifier,
  only looks at the sessions with that `sid` or `sub`, so it takes the same time however many
  sessions there are. An event that names the user by `email`, `phone_number`, a `scim` resource or
  `aliases` is compared with every session, and so is every event if you provide a
  `SsfSessionMatcher` bean. That takes about 30 ms per event with 100,000 sessions.
- **Issuers**: only sessions of users of the issuers the transmitter is responsible for are terminated,
  by the `iss` claim of the ID token: by default the issuer of the transmitter, plus those of
  `easyssf.receiver.subject-issuers` if the identity provider the users log in at is not the
  transmitter. An event that names another issuer is ignored with a warning, and an identifier that
  names no issuer (an email address, a session identifier) does not reach the users of another identity
  provider that log in to the same application.
- **Matching**: a session by its `sid`, and by the issuer of its user if the event names one; a user by
  `iss` and `sub` of an `iss_sub` identifier (both have to match), by `email` (case-insensitive) or by
  `phone_number`; `aliases` match if any of their identifiers does; a `scim` resource by the attributes
  and claims of `easyssf.receiver.oidc-client.scim-attribute-claims`, by default `externalId` and `id`
  against `sub` and `userName` against `preferred_username`. Matching can be customized with a
  `SsfSessionMatcher` bean; its `matches(subject, authentication, issuers)` decides which issuer a
  session belongs to, for logins without an `iss` claim for instance.
- **What an event does** is a mapping of event types to actions, with the table above as its default:

  ```yaml
  easyssf:
    receiver:
      oidc-client:
        event-actions:
          CaepSessionRevoked: terminate-session   # the session the event names, or all of the user if it names none
          CaepCredentialChange: logout-user       # all sessions of the user
          CaepTokenClaimsChange: log              # logged with its subject, nothing ended
          CaepAssuranceLevelChange: require-authentication   # the login is taken out of the session, the session stays
  ```

  `require-authentication` takes the login out of the session and keeps what else it holds; the
  next request is sent to the identity provider. The session goes on for the same user only, which
  is the same name from the same issuer through the same client registration: if
  another user logs in to it, everything it held for the first is removed before the second gets
  to see it. Whether the user has to prove who they are is the identity provider's decision: one
  that still has its own session for the user logs them in again without asking. The starter does
  not yet ask it to (`prompt=login`, `max_age`, `acr_values`) and does not check what came back.

  `ignore` does nothing and takes a default away. An event type is named by its alias, or by its URI
  in brackets (`"[https://events.example/account-locked]": logout-user`). Entries add to the
  defaults.
- **Actions of your own** have a name of their own. Declare a `SsfEventAction` bean and map events
  to its name; a bean with the name of an action of the starter replaces that one. A name nobody has
  fails the start and lists the names there are.

  ```java
  @Bean
  SsfEventAction requireAuthentication(MyReauthentication reauthentication) {
      return new SsfEventAction() {
          public String name() {
              return "require-authentication";
          }

          public void apply(SsfEvent event, SsfEventContext eventContext) {
              reauthentication.require(eventContext.subjectFor(event.eventType()));
          }
      };
  }
  ```

  ```yaml
  easyssf.receiver.oidc-client.event-actions.CaepAssuranceLevelChange: require-authentication
  ```

  An action is called once for each event of its types, is idempotent, and has the SET delivered
  again when it throws. An application that would rather not map at all declares a
  `SsfEventHandler` bean, which is called for every verified SET next to the handlers of the starter
  (see [Handling events yourself](../README.md#handling-events-yourself)), and sets the events it
  takes over to `ignore`.
- `credential-change` terminates sessions for every kind of change (including a newly added
  credential). To be more selective, set `event-actions.CaepCredentialChange: ignore` and call
  `SsfSessionTerminator` from your own handler.

### Sessions in Spring Session

An application on several instances usually keeps its sessions in a store they share, with Spring
Session. The starter notices: when the application has a session repository that finds sessions by
principal name (`FindByIndexNameSessionRepository`), a `SpringSessionSsfSessionTerminator` deletes the
sessions of an event there, whichever instance they were created on. Nothing is to configure, apart
from Spring Session itself:

| Store | Finds sessions by principal name |
|---|---|
| JDBC (`spring-boot-starter-session-jdbc`) | yes |
| Redis or Valkey (`spring-boot-starter-session-data-redis`) | with `spring.session.data.redis.repository-type=indexed`; the default repository does not, and the starter logs a warning on startup. Tested with Redis 8.4 |
| another store | if its repository implements `FindByIndexNameSessionRepository` |

The stores of Spring Session index their sessions by principal name and by nothing else. The
terminator therefore looks the sessions up by the user of an event and lets the `SsfSessionMatcher`
decide about each, with the same rules as for the sessions of the servlet container. What that means
for the subject of an event:

| Subject of the event | Effect |
|---|---|
| a user by `iss_sub`, alone or with a session (`complex`, as Keycloak sends it) | the session named, or all sessions of the user |
| an `opaque` identifier that is the `sub` of a user | all sessions of the user |
| a `scim` resource | the sessions of the user whose `sub` is its `externalId` or `id` (the attributes compared with `sub` in `oidc-client.scim-attribute-claims`) |
| `aliases` | by the identifiers among them that name a `sub` |
| an email address, a phone number, a session without its user | none, with a warning in the log: the store cannot be asked for them |

The principal name of an OpenID Connect login is the claim named by `user-name-attribute` of the
client registration, the `sub` by default. If yours is another claim, or to find the sessions for an
email address, provide a `SsfPrincipalNameResolver` bean that returns the principal names for the
subject of an event:

```java
@Bean
SsfPrincipalNameResolver principalNames(UserDirectory users) {
    // the principal name is the email address; iss_sub subjects are looked up in the user directory
    return (subject) -> (subject.email() != null) ? List.of(subject.email())
            : users.emailsOf(subject.issuer(), subject.subject());
}
```

The sessions found under these names are still compared with the subject, so a name too many does no
harm. Sessions of users of another issuer than the ones the transmitter is responsible for are left
alone, as in the servlet container.

**SCIM Events** (RFC 9967, see the [root README](../README.md#scim-events)): the deactivation and
the deletion of a SCIM user usually mean the user may no longer be logged in. To end their local
sessions, add the events to the user events. Which SCIM resource is which logged-in user is not
something SCIM or OpenID Connect define: it is a decision of your deployment, about identifiers the
SCIM service provider and the OpenID Provider happen to share, and the mapping below is where you
state it. A `scim` subject is matched with the logged-in user by comparing attributes of the resource
with claims: by default `externalId` and `id` (the `id`
attribute, or the last segment of the `uri`) with `sub`, and `userName` with `preferred_username`. If
your SCIM service provider and your OpenID Provider share other identifiers, configure the pairs; a
multi-valued attribute such as `emails` matches if any of its values does, and values compared with
the `email` claim match ignoring case:

```yaml
easyssf:
  receiver:
    oidc-client:
      event-actions:
        ScimProvDeactivate: logout-user
        ScimProvDelete: logout-user
      scim-attribute-claims:
        externalId: sub
        emails: email
```

## Push endpoint

```yaml
easyssf.receiver.push.endpoint-path: /ssf/push   # relative to the DispatcherServlet
```

A SET is verified and handled *before* it is acknowledged:

| Condition | Response |
|---|---|
| SET verified and handled, or a duplicate | `202 Accepted` |
| `expected-auth-header` configured and `Authorization` header does not match | `401` with `{"err":"authentication_failed"}` |
| SET malformed, badly signed, not typed `secevent+jwt`, missing claims | `400` with `{"err":"invalid_request"}` |
| wrong `iss` / `aud` | `400` with `{"err":"invalid_issuer"}` / `{"err":"invalid_audience"}` |
| transmitter metadata or keys cannot be retrieved | `503`, the transmitter should retry |
| an `SsfEventHandler` failed | `500`, the transmitter should retry |
| not a `POST` | `405` |

### An endpoint per transmitter

By default all transmitters push to the one endpoint, and the `iss` claim of a SET tells which of them
sent it. With `easyssf.receiver.push.endpoints=per-transmitter` every transmitter that delivers by push
gets an endpoint of its own instead, at the endpoint path followed by its name, the way Spring
Security's OAuth 2.0 client has a callback per registration. `both` keeps the shared endpoint next to
them.

```yaml
easyssf:
  receiver:
    transmitter-issuer: https://idp.example/realms/employees     # pushes to /ssf/push/default
    push:
      endpoints: per-transmitter
      expected-auth-header: Bearer ${EMPLOYEES_PUSH_SECRET}
    transmitters:
      customers:                                                 # pushes to /ssf/push/customers
        transmitter-issuer: https://idp.example/realms/customers
        push:
          expected-auth-header: Bearer ${CUSTOMERS_PUSH_SECRET}
```

The endpoint of a transmitter differs from the shared one in three ways:

- It checks the `expected-auth-header` of its transmitter before it reads the body. The shared
  endpoint of a receiver with several transmitters has to read the SET first to know whose header to
  expect.
- It only accepts the SETs of its transmitter. A valid SET of another transmitter of the receiver is
  rejected with `400` and `{"err":"invalid_issuer"}`.
- Its path names the transmitter, so a reverse proxy or your own `SecurityFilterChain` can treat the
  transmitters differently: rate limits, IP ranges, access logs.

A name that is not the one of a transmitter that delivers by push is answered with `404`. If the
receiver manages the stream, point `push.delivery-endpoint-url` of each transmitter at its endpoint;
with `per-transmitter` the starter logs a warning on startup for a URL that does not end with that
path. The unnamed transmitter configured at `easyssf.receiver.*` is called `default`.

### Spring Security

The transmitter has no session, CSRF token or access token for your application. The starter
therefore registers a dedicated `SecurityFilterChain` for the paths of the push endpoints only (stateless, no
CSRF, `permitAll`); it takes precedence over your own filter chains and does not replace Spring Boot's
default security. The SET itself is authenticated by its signature and, if configured, the
`Authorization` header.

Set `easyssf.receiver.push.security.enabled=false` to secure the endpoint in your own filter chain
instead.

## POLL delivery

With `easyssf.receiver.delivery-method=poll` the application has no push endpoint. Instead the `SsfPoller`
fetches SETs from the poll endpoint of the stream (RFC 8936):

```yaml
easyssf:
  receiver:
    delivery-method: poll
    stream:
      id: 7d9a4e13-…            # a stream created at the transmitter, or management: receiver
    poll:
      interval: 30s
    oauth2: …                    # see "Calling the transmitter"
```

- The poll endpoint is taken from the stream (`stream.id` or a stream managed by the receiver), or set
  it with `easyssf.receiver.poll.endpoint-url`. Either way it must use `https` (`http` on loopback
  addresses only, or with `allow-insecure-http`), as the access token is sent to it.
- A SET is acknowledged after it was handled. An invalid SET is reported to the transmitter (`setErrs`).
  A SET that could not be handled is neither acknowledged nor reported and is delivered again.
- If more SETs are available than `poll.max-events`, they are fetched right away.
- `429` / `503` responses with a `Retry-After` header (in seconds) pause the polling, for at most
  `easyssf.receiver.poll.rate-limit.max-backoff` (5 minutes). A `429` without the header pauses for
  `easyssf.receiver.poll.rate-limit.fallback-backoff`, if set.
- With `easyssf.receiver.poll.auto-startup=false` nothing is polled until you call `SsfPoller.pollNow()`.
- **Acknowledgements** ride on the next poll request (RFC 8936, section 2.4) and wait in an
  `SsfPollAckStore` until a request has carried them. In memory by default; with a `JdbcTemplate` they
  are kept in the table `EASYSSF_POLL_ACK` (see [Keeping state in the database](#keeping-state-in-the-database)),
  so that a SET handled right before a restart is acknowledged afterwards instead of being delivered
  again and skipped as a duplicate. `stop()` sends the pending acknowledgements with a last request.
  The health details show them as `pendingAcks`, the gauge `easyssf.receiver.poll.pending-acks` too.
- **Long polling**: by default every request asks the transmitter to answer at once
  (`returnImmediately: true`) and the transmitter is polled every `poll.interval`. With
  `easyssf.receiver.poll.long-polling=true` the poller keeps one request outstanding instead: the
  transmitter holds it until SETs are available or its hold time elapses (section 2.5), and the next
  request goes out as soon as the response was handled. Set `poll.long-polling-hold` to the hold time
  agreed with the transmitter (30 seconds by default); the request waits that long plus a margin. A
  transmitter that answers an empty long poll at once is polled every `poll.interval` nevertheless.
  Whether Keycloak holds poll requests has not been verified; its default remains short polling.
  The first poll follows the registration of the stream at once: the registrar wakes the poller up,
  and until the endpoint is known the poller looks again every second rather than waiting
  `poll.interval`.
  With long polling on, the poller calls the transmitter with the JDK HTTP client even if the
  application has a `RestClient`, because the `RestClient` has no timeout per request
  (`SsfRemoteTransmitterFactory.pollHttpClient`); a poller bean of your own, built with
  `SsfRemoteTransmitterFactory.poller(...)`, uses whatever client you pass.

## Stream management

By default the stream is created at the transmitter (`easyssf.receiver.stream.management=transmitter`).
If you configure its identifier with `easyssf.receiver.stream.id`, the application looks the stream up on
startup to learn its audience and poll endpoint.

With `easyssf.receiver.stream.management=receiver` the application manages the stream itself:

```yaml
easyssf:
  receiver:
    stream:
      management: receiver
      events-requested: CaepSessionRevoked, CaepCredentialChange
    push:
      # how the transmitter reaches the push endpoint (not needed for delivery-method: poll)
      delivery-endpoint-url: https://my-app.example/ssf/push
      expected-auth-header: Bearer ${SSF_PUSH_SECRET}   # the transmitter is told to send it
    oauth2: …                                           # see "Calling the transmitter"
```

On startup the `SsfStreamRegistrar`

1. reuses the stream of the receiver that has the desired delivery (same method, for PUSH the same
   endpoint), and updates its requested events if they differ. With an `expected-auth-header` the
   delivery is sent again on every start, as transmitters do not return the header and a changed one
   has to reach them,
2. otherwise creates the stream,
3. and if the transmitter refuses a second stream (`409`, Keycloak allows one per receiver), changes
   the existing one to the desired delivery.

This happens in the background and is retried with a growing delay (up to 30s), a transmitter that
is down does not keep the application from starting. As long as `easyssf.receiver.expected-audience` is
not set, the audience of the stream is used to validate SETs once the stream is known; until then a
pushed SET is answered with `503` and a polled one left unacknowledged, so the transmitter delivers
it again.
`easyssf.receiver.stream.delete-on-shutdown=true` deletes the stream when the application stops.

Things to know:

- **Several instances** register under the same credentials and reuse the one stream, as the
  registrar finds it on startup. Several instances that start at the same time against a transmitter
  with no stream yet may each create one, unless the transmitter allows a single stream per receiver
  (Keycloak does); every event is then delivered once per stream, with a `jti` of its own, which the
  dedup store cannot tell apart. Start one instance first, or let the transmitter manage the stream.
- **`delete-on-shutdown` is for a single instance**: the stream is shared, so the first instance to
  stop deletes it for the others, and the next one to start creates a new stream with a new audience.

The `SsfStreamClient` bean gives access to the whole stream management API (SSF 1.0, section 8.1):

```java
streamClient.getStreams();
streamClient.updateStatus(streamId, SsfStreamStatus.PAUSED, "maintenance");
streamClient.addSubject(streamId, Map.of("format", "email", "email", "user@example.com"), true);
streamClient.requestVerification(streamId, "my-state");
```

The identifier of the current stream is available from the `SsfReceiverStream` bean. To verify the
stream, request the verification through the `SsfStreamVerification` bean: it generates the `state`
and rejects a verification event that echoes another state, or names another stream, with
`invalid_state` / `invalid_request`:

```java
streamVerification.requestVerification(streamClient, receiverStream.getStreamId());
```

The answer is waited for 5 minutes (`SsfStreamVerification.setPendingStateLifetime`). The states are
kept in memory: with several instances the verification event may be pushed to another instance than
the one that asked, which accepts it unless it waits for an answer of its own.

## Several transmitters

The settings at `easyssf.receiver.*` implicitly configure one transmitter, named `default`. An application that
receives events from several transmitters, several identity providers, or OAuth authorizationsServers for instance, 
configures the others under `easyssf.receiver.transmitters.<name>.*`, each with the same settings a transmitter has
(issuer, metadata and JWK Set URLs, audience, delivery method, push header, poll, stream, token
credentials, SET validation) and each complete on its own, nothing is inherited from the default one:

```yaml
easyssf:
  receiver:
    transmitter-issuer: https://idp.example/realms/employees       # the default transmitter, push
    push:
      expected-auth-header: Bearer ${EMPLOYEES_PUSH_SECRET}
    transmitters:
      customers:                                                   # a second one, polled
        transmitter-issuer: https://idp.example/realms/customers
        delivery-method: poll
        stream:
          management: receiver
        oauth2:
          token-uri: https://idp.example/realms/customers/protocol/openid-connect/token
          client-id: my-receiver
          client-secret: ${CUSTOMERS_RECEIVER_CLIENT_SECRET}
```

- The `iss` claim of a SET selects the transmitter that verifies it, so one push endpoint serves all
  of them; each transmitter authenticates with its own `expected-auth-header`. Polled transmitters
  are polled independently. To give every transmitter a push endpoint of its own, see
  [An endpoint per transmitter](#an-endpoint-per-transmitter).
- The beans (`SsfStreamClient`, `SsfReceiverStream`, `SsfPoller`, ...) belong to the default
  transmitter, so replacing them works as before. The `SsfRemoteTransmitters` bean holds every transmitter
  by name and by issuer, with its stream client, stream, registrar and poller; `SsfRemoteTransmitterCustomizer`
  beans customize transmitters before they are built. Only named transmitters, without a default one,
  are fine as well.
- Each transmitter is responsible for its own issuer only, see [Tenants](#tenants). Handlers see the
  issuer in `eventContext.eventToken().iss()` and the issuers the transmitter is responsible for in
  `eventContext.subjectIssuers()`. The metrics carry a `transmitter` tag with the name of the
  transmitter, and the health indicator lists every transmitter under its name.
- Dedup, the database, metrics, HTTP timeouts, the push endpoint path and the resource server and
  OIDC client integrations are shared by all transmitters.

### Tenants

An application whose tenants log in with an identity provider each configures one transmitter per
tenant. A SET is verified with the keys, the audience and the push header of the transmitter its
`iss` names, and it only takes effect on the sessions and access tokens of that issuer: the
identity provider of a tenant cannot end the sessions or revoke the tokens of the users of
another, whatever subject its event names. That holds for the identifiers that name an issuer
(`iss_sub`), where an event that names another one is ignored with a warning, and for those that
name none (`email`, `phone_number`, `opaque`, `scim`, a session identifier), which are only
compared with the sessions whose ID token has the `iss` of the transmitter.

If the transmitter of a tenant is not the issuer of its tokens, name the issuers it is responsible for
besides its own:

```yaml
easyssf:
  receiver:
    transmitters:
      acme:
        transmitter-issuer: https://ssf.acme.example
        subject-issuers: https://login.acme.example
```

The same property serves tenants that have an identity provider each but share one transmitter:
configure that transmitter once and list the issuers of the tenants.

```yaml
easyssf:
  receiver:
    transmitter-issuer: https://ssf.example
    subject-issuers:
      - https://login.acme.example
      - https://login.globex.example
```

Such a transmitter has to say which tenant it means, by naming the issuer in the subject: an
`iss_sub` identifier, or a session together with its user.

- An identifier that names no issuer (an email address, a session identifier alone) is compared
  with the sessions of all the listed issuers, so the same email address in two tenants ends the
  sessions of both users.
- Access tokens are not revoked by such an identifier at all: the revocation is recorded at the
  issuer of the transmitter, which none of the tokens carries.
- The `tenant` member of a complex subject is not interpreted.

Not covered are tenants that share an identity provider and have a transmitter or a stream each.
Two transmitters cannot have the same issuer, and where they have issuers of their own and list the
shared one in `subject-issuers`, each of them reaches the users of every tenant: the `iss` of a
session or token does not tell the tenant.

With `easyssf.receiver.push.endpoints=per-transmitter` every tenant also pushes to an endpoint of its
own, which takes the header and the SETs of that tenant only, see
[An endpoint per transmitter](#an-endpoint-per-transmitter).

Your own handlers get no such protection for free: compare what the subject names with
`eventContext.subjectIssuers()` before acting on it. The transmitters are those of the
configuration; adding one for a new tenant needs a restart.

## Keeping state in the database

By default the receiver remembers in memory which SETs it processed and which sessions and subjects
were revoked. That state is lost on restart and not shared between instances.

If the application has a `JdbcTemplate` (with `spring-boot-starter-jdbc`, Spring Data JDBC or JPA),
the state is kept in its database instead, without further configuration:

| Table | Store | Content |
|---|---|---|
| `EASYSSF_PROCESSED_SET` | `JdbcSsfJtiDedupStore` | the SETs that were processed or are being processed (`STATE`), forgotten after `easyssf.receiver.dedup.retention` (7 days) |
| `EASYSSF_REVOCATION` | `JdbcSsfTokenRevocationStore` | revoked sessions and subjects, per issuer, removed after `easyssf.receiver.resource-server.revocation-ttl` |
| `EASYSSF_POLL_ACK` | `JdbcSsfPollAckStore` | acknowledgements and error reports a polling receiver owes its transmitter until a poll request carried them, forgotten after `easyssf.receiver.jdbc.ack-retention` (7 days) |

- **Tables**: the schema of the stores has versions. In an embedded database (H2, HSQLDB, Derby)
  the tables are created on startup and brought to the schema of the release, and with
  `easyssf.receiver.jdbc.initialize-schema=always` in any other database as well: the receiver applies
  the numbered migrations a database has not seen, each once, and notes them in the table
  `EASYSSF_SCHEMA_VERSION` as the component `receiver`. Of several instances that start together one
  does the work and the others wait. All tables of the stores are created, also the one of a store
  the application does not use.
- **With a migration tool** of your own leave `initialize-schema` at `never` for such a database and
  run the scripts under
  [`migration/`](../easyssf-receiver-jdbc/src/main/resources/org/easyssf/receiver/jdbc/migration)
  (`classpath:org/easyssf/receiver/jdbc/migration/`, named for Flyway, plain SQL for Liquibase and
  others): `V1__baseline.sql` is the schema of release 0.9.0, each later number is one change, with
  a script for a database where its SQL differs (`V2__exact_identifiers.mysql.sql`).
  [`schema.sql`](../easyssf-receiver-jdbc/src/main/resources/org/easyssf/receiver/jdbc/schema.sql)
  is the current schema for a database that is new. If a table or a column is missing, or the
  version table says the tables are behind, the application fails on startup with what to run,
  rather than on the first event. The stores use plain SQL (`VARCHAR`, `BIGINT`, no vendor syntax;
  a result limit is applied by the JDBC driver) and are tested on H2, PostgreSQL, MySQL and MariaDB.
- **A migration that fails** stays noted as started, as most databases do not undo a schema change,
  and every later start refuses and names it. Look at the tables, finish or undo the change, and
  remove its row from `EASYSSF_SCHEMA_VERSION` (`COMPONENT = 'receiver'`), or set its `FINISHED_AT`.
- **MySQL and MariaDB** need exact identifier comparisons. For example, `order-A` and `order-a`
  are distinct event IDs (RFC 7519, section 4.1.7). That is migration 2: it gives the identifier
  columns `utf8mb4_0900_bin` on MySQL and `utf8mb4_nopad_bin` on MariaDB, to preserve case, accents,
  trailing spaces and distinct Unicode sequences, and **rebuilds the tables**. With
  `initialize-schema=always` it runs on startup, which takes as long as the tables are large; the
  other instances wait up to 30 minutes for it. It fails on a table with rows that are the same
  once they are compared exactly, or with a character set that does not keep the identifiers. To
  choose the moment yourself, or after running `schema.sql` by hand, run
  [`schema-mysql.sql`](../easyssf-receiver-jdbc/src/main/resources/org/easyssf/receiver/jdbc/schema-mysql.sql)
  or
  [`schema-mariadb.sql`](../easyssf-receiver-jdbc/src/main/resources/org/easyssf/receiver/jdbc/schema-mariadb.sql)
  once with your table prefix. Use the MariaDB driver for MariaDB. The stores check Unicode storage
  and exact comparisons at startup and fail if a table is incompatible.
- **Several instances**: the default only sees the container sessions of the instance that received
  the SET. If the application keeps its sessions with Spring Session, the starter terminates them in
  the store instead, for all instances, see [Sessions in Spring
  Session](#sessions-in-spring-session). For any other session store provide your own
  `SsfSessionTerminator` bean.
- **Many sessions**: an event that names a session, or a user by `iss_sub` or an opaque identifier,
  only looks at the sessions with that `sid` or `sub`, so it takes the same time however many
  sessions there are. An event that names the user by `email`, `phone_number`, a `scim` resource or
  `aliases` is compared with every session, and so is every event if you provide a
  `SsfSessionMatcher` bean. That takes about 30 ms per event with 100,000 sessions.
- **Issuers**: only sessions of users of the issuers the transmitter is responsible for are terminated,
  by the `iss` claim of the ID token: by default the issuer of the transmitter, plus those of
  `easyssf.receiver.subject-issuers` if the identity provider the users log in at is not the
  transmitter. An event that names another issuer is ignored with a warning, and an identifier that
  names no issuer (an email address, a session identifier) does not reach the users of another identity
  provider that log in to the same application.
- **Matching**: a session by its `sid`, and by the issuer of its user if the event names one; a user by
  `iss` and `sub` of an `iss_sub` identifier (both have to match), by `email` (case-insensitive) or by
  `phone_number`; `aliases` match if any of their identifiers does; a `scim` resource by the attributes
  and claims of `easyssf.receiver.oidc-client.scim-attribute-claims`, by default `externalId` and `id`
  against `sub` and `userName` against `preferred_username`. Matching can be customized with a
  `SsfSessionMatcher` bean; its `matches(subject, authentication, issuers)` decides which issuer a
  session belongs to, for logins without an `iss` claim for instance.
- **What an event does** is a mapping of event types to actions, with the table above as its default:

  ```yaml
  easyssf:
    receiver:
      oidc-client:
        event-actions:
          CaepSessionRevoked: terminate-session   # the session the event names, or all of the user if it names none
          CaepCredentialChange: logout-user       # all sessions of the user
          CaepTokenClaimsChange: log              # logged with its subject, nothing ended
          CaepAssuranceLevelChange: require-authentication   # the login is taken out of the session, the session stays
  ```

  `require-authentication` takes the login out of the session and keeps what else it holds; the
  next request is sent to the identity provider. The session goes on for the same user only, which
  is the same name from the same issuer through the same client registration: if
  another user logs in to it, everything it held for the first is removed before the second gets
  to see it. Whether the user has to prove who they are is the identity provider's decision: one
  that still has its own session for the user logs them in again without asking. The starter does
  not yet ask it to (`prompt=login`, `max_age`, `acr_values`) and does not check what came back.

  `ignore` does nothing and takes a default away. An event type is named by its alias, or by its URI
  in brackets (`"[https://events.example/account-locked]": logout-user`). Entries add to the
  defaults.
- **Actions of your own** have a name of their own. Declare a `SsfEventAction` bean and map events
  to its name; a bean with the name of an action of the starter replaces that one. A name nobody has
  fails the start and lists the names there are.

  ```java
  @Bean
  SsfEventAction requireAuthentication(MyReauthentication reauthentication) {
      return new SsfEventAction() {
          public String name() {
              return "require-authentication";
          }

          public void apply(SsfEvent event, SsfEventContext eventContext) {
              reauthentication.require(eventContext.subjectFor(event.eventType()));
          }
      };
  }
  ```

  ```yaml
  easyssf.receiver.oidc-client.event-actions.CaepAssuranceLevelChange: require-authentication
  ```

  An action is called once for each event of its types, is idempotent, and has the SET delivered
  again when it throws. An application that would rather not map at all declares a
  `SsfEventHandler` bean, which is called for every verified SET next to the handlers of the starter
  (see [Handling events yourself](../README.md#handling-events-yourself)), and sets the events it
  takes over to `ignore`.
- `credential-change` terminates sessions for every kind of change (including a newly added
  credential). To be more selective, set `event-actions.CaepCredentialChange: ignore` and call
  `SsfSessionTerminator` from your own handler.

### Sessions in Spring Session

An application on several instances usually keeps its sessions in a store they share, with Spring
Session. The starter notices: when the application has a session repository that finds sessions by
principal name (`FindByIndexNameSessionRepository`), a `SpringSessionSsfSessionTerminator` deletes the
sessions of an event there, whichever instance they were created on. Nothing is to configure, apart
from Spring Session itself:

| Store | Finds sessions by principal name |
|---|---|
| JDBC (`spring-boot-starter-session-jdbc`) | yes |
| Redis or Valkey (`spring-boot-starter-session-data-redis`) | with `spring.session.data.redis.repository-type=indexed`; the default repository does not, and the starter logs a warning on startup. Tested with Redis 8.4 |
| another store | if its repository implements `FindByIndexNameSessionRepository` |

The stores of Spring Session index their sessions by principal name and by nothing else. The
terminator therefore looks the sessions up by the user of an event and lets the `SsfSessionMatcher`
decide about each, with the same rules as for the sessions of the servlet container. What that means
for the subject of an event:

| Subject of the event | Effect |
|---|---|
| a user by `iss_sub`, alone or with a session (`complex`, as Keycloak sends it) | the session named, or all sessions of the user |
| an `opaque` identifier that is the `sub` of a user | all sessions of the user |
| a `scim` resource | the sessions of the user whose `sub` is its `externalId` or `id` (the attributes compared with `sub` in `oidc-client.scim-attribute-claims`) |
| `aliases` | by the identifiers among them that name a `sub` |
| an email address, a phone number, a session without its user | none, with a warning in the log: the store cannot be asked for them |

The principal name of an OpenID Connect login is the claim named by `user-name-attribute` of the
client registration, the `sub` by default. If yours is another claim, or to find the sessions for an
email address, provide a `SsfPrincipalNameResolver` bean that returns the principal names for the
subject of an event:

```java
@Bean
SsfPrincipalNameResolver principalNames(UserDirectory users) {
    // the principal name is the email address; iss_sub subjects are looked up in the user directory
    return (subject) -> (subject.email() != null) ? List.of(subject.email())
            : users.emailsOf(subject.issuer(), subject.subject());
}
```

The sessions found under these names are still compared with the subject, so a name too many does no
harm. Sessions of users of another issuer than the ones the transmitter is responsible for are left
alone, as in the servlet container.

**SCIM Events** (RFC 9967, see the [root README](../README.md#scim-events)): the deactivation and
the deletion of a SCIM user usually mean the user may no longer be logged in. To end their local
sessions, add the events to the user events. Which SCIM resource is which logged-in user is not
something SCIM or OpenID Connect define: it is a decision of your deployment, about identifiers the
SCIM service provider and the OpenID Provider happen to share, and the mapping below is where you
state it. A `scim` subject is matched with the logged-in user by comparing attributes of the resource
with claims: by default `externalId` and `id` (the `id`
attribute, or the last segment of the `uri`) with `sub`, and `userName` with `preferred_username`. If
your SCIM service provider and your OpenID Provider share other identifiers, configure the pairs; a
multi-valued attribute such as `emails` matches if any of its values does, and values compared with
the `email` claim match ignoring case:

```yaml
easyssf:
  receiver:
    oidc-client:
      event-actions:
        ScimProvDeactivate: logout-user
        ScimProvDelete: logout-user
      scim-attribute-claims:
        externalId: sub
        emails: email
```

## Push endpoint

```yaml
easyssf.receiver.push.endpoint-path: /ssf/push   # relative to the DispatcherServlet
```

A SET is verified and handled *before* it is acknowledged:

| Condition | Response |
|---|---|
| SET verified and handled, or a duplicate | `202 Accepted` |
| `expected-auth-header` configured and `Authorization` header does not match | `401` with `{"err":"authentication_failed"}` |
| SET malformed, badly signed, not typed `secevent+jwt`, missing claims | `400` with `{"err":"invalid_request"}` |
| wrong `iss` / `aud` | `400` with `{"err":"invalid_issuer"}` / `{"err":"invalid_audience"}` |
| transmitter metadata or keys cannot be retrieved | `503`, the transmitter should retry |
| an `SsfEventHandler` failed | `500`, the transmitter should retry |
| not a `POST` | `405` |

### An endpoint per transmitter

By default all transmitters push to the one endpoint, and the `iss` claim of a SET tells which of them
sent it. With `easyssf.receiver.push.endpoints=per-transmitter` every transmitter that delivers by push
gets an endpoint of its own instead, at the endpoint path followed by its name, the way Spring
Security's OAuth 2.0 client has a callback per registration. `both` keeps the shared endpoint next to
them.

```yaml
easyssf:
  receiver:
    transmitter-issuer: https://idp.example/realms/employees     # pushes to /ssf/push/default
    push:
      endpoints: per-transmitter
      expected-auth-header: Bearer ${EMPLOYEES_PUSH_SECRET}
    transmitters:
      customers:                                                 # pushes to /ssf/push/customers
        transmitter-issuer: https://idp.example/realms/customers
        push:
          expected-auth-header: Bearer ${CUSTOMERS_PUSH_SECRET}
```

The endpoint of a transmitter differs from the shared one in three ways:

- It checks the `expected-auth-header` of its transmitter before it reads the body. The shared
  endpoint of a receiver with several transmitters has to read the SET first to know whose header to
  expect.
- It only accepts the SETs of its transmitter. A valid SET of another transmitter of the receiver is
  rejected with `400` and `{"err":"invalid_issuer"}`.
- Its path names the transmitter, so a reverse proxy or your own `SecurityFilterChain` can treat the
  transmitters differently: rate limits, IP ranges, access logs.

A name that is not the one of a transmitter that delivers by push is answered with `404`. If the
receiver manages the stream, point `push.delivery-endpoint-url` of each transmitter at its endpoint;
with `per-transmitter` the starter logs a warning on startup for a URL that does not end with that
path. The unnamed transmitter configured at `easyssf.receiver.*` is called `default`.

### Spring Security

The transmitter has no session, CSRF token or access token for your application. The starter
therefore registers a dedicated `SecurityFilterChain` for the paths of the push endpoints only (stateless, no
CSRF, `permitAll`); it takes precedence over your own filter chains and does not replace Spring Boot's
default security. The SET itself is authenticated by its signature and, if configured, the
`Authorization` header.

Set `easyssf.receiver.push.security.enabled=false` to secure the endpoint in your own filter chain
instead.

## POLL delivery

With `easyssf.receiver.delivery-method=poll` the application has no push endpoint. Instead the `SsfPoller`
fetches SETs from the poll endpoint of the stream (RFC 8936):

```yaml
easyssf:
  receiver:
    delivery-method: poll
    stream:
      id: 7d9a4e13-…            # a stream created at the transmitter, or management: receiver
    poll:
      interval: 30s
    oauth2: …                    # see "Calling the transmitter"
```

- The poll endpoint is taken from the stream (`stream.id` or a stream managed by the receiver), or set
  it with `easyssf.receiver.poll.endpoint-url`. Either way it must use `https` (`http` on loopback
  addresses only, or with `allow-insecure-http`), as the access token is sent to it.
- A SET is acknowledged after it was handled. An invalid SET is reported to the transmitter (`setErrs`).
  A SET that could not be handled is neither acknowledged nor reported and is delivered again.
- If more SETs are available than `poll.max-events`, they are fetched right away.
- `429` / `503` responses with a `Retry-After` header (in seconds) pause the polling, for at most
  `easyssf.receiver.poll.rate-limit.max-backoff` (5 minutes). A `429` without the header pauses for
  `easyssf.receiver.poll.rate-limit.fallback-backoff`, if set.
- With `easyssf.receiver.poll.auto-startup=false` nothing is polled until you call `SsfPoller.pollNow()`.
- **Acknowledgements** ride on the next poll request (RFC 8936, section 2.4) and wait in an
  `SsfPollAckStore` until a request has carried them. In memory by default; with a `JdbcTemplate` they
  are kept in the table `EASYSSF_POLL_ACK` (see [Keeping state in the database](#keeping-state-in-the-database)),
  so that a SET handled right before a restart is acknowledged afterwards instead of being delivered
  again and skipped as a duplicate. `stop()` sends the pending acknowledgements with a last request.
  The health details show them as `pendingAcks`, the gauge `easyssf.receiver.poll.pending-acks` too.
- **Long polling**: by default every request asks the transmitter to answer at once
  (`returnImmediately: true`) and the transmitter is polled every `poll.interval`. With
  `easyssf.receiver.poll.long-polling=true` the poller keeps one request outstanding instead: the
  transmitter holds it until SETs are available or its hold time elapses (section 2.5), and the next
  request goes out as soon as the response was handled. Set `poll.long-polling-hold` to the hold time
  agreed with the transmitter (30 seconds by default); the request waits that long plus a margin. A
  transmitter that answers an empty long poll at once is polled every `poll.interval` nevertheless.
  Whether Keycloak holds poll requests has not been verified; its default remains short polling.
  The first poll follows the registration of the stream at once: the registrar wakes the poller up,
  and until the endpoint is known the poller looks again every second rather than waiting
  `poll.interval`.
  With long polling on, the poller calls the transmitter with the JDK HTTP client even if the
  application has a `RestClient`, because the `RestClient` has no timeout per request
  (`SsfRemoteTransmitterFactory.pollHttpClient`); a poller bean of your own, built with
  `SsfRemoteTransmitterFactory.poller(...)`, uses whatever client you pass.

## Stream management

By default the stream is created at the transmitter (`easyssf.receiver.stream.management=transmitter`).
If you configure its identifier with `easyssf.receiver.stream.id`, the application looks the stream up on
startup to learn its audience and poll endpoint.

With `easyssf.receiver.stream.management=receiver` the application manages the stream itself:

```yaml
easyssf:
  receiver:
    stream:
      management: receiver
      events-requested: CaepSessionRevoked, CaepCredentialChange
    push:
      # how the transmitter reaches the push endpoint (not needed for delivery-method: poll)
      delivery-endpoint-url: https://my-app.example/ssf/push
      expected-auth-header: Bearer ${SSF_PUSH_SECRET}   # the transmitter is told to send it
    oauth2: …                                           # see "Calling the transmitter"
```

On startup the `SsfStreamRegistrar`

1. reuses the stream of the receiver that has the desired delivery (same method, for PUSH the same
   endpoint), and updates its requested events if they differ. With an `expected-auth-header` the
   delivery is sent again on every start, as transmitters do not return the header and a changed one
   has to reach them,
2. otherwise creates the stream,
3. and if the transmitter refuses a second stream (`409`, Keycloak allows one per receiver), changes
   the existing one to the desired delivery.

This happens in the background and is retried with a growing delay (up to 30s), a transmitter that
is down does not keep the application from starting. As long as `easyssf.receiver.expected-audience` is
not set, the audience of the stream is used to validate SETs once the stream is known; until then a
pushed SET is answered with `503` and a polled one left unacknowledged, so the transmitter delivers
it again.
`easyssf.receiver.stream.delete-on-shutdown=true` deletes the stream when the application stops.

Things to know:

- **Several instances** register under the same credentials and reuse the one stream, as the
  registrar finds it on startup. Several instances that start at the same time against a transmitter
  with no stream yet may each create one, unless the transmitter allows a single stream per receiver
  (Keycloak does); every event is then delivered once per stream, with a `jti` of its own, which the
  dedup store cannot tell apart. Start one instance first, or let the transmitter manage the stream.
- **`delete-on-shutdown` is for a single instance**: the stream is shared, so the first instance to
  stop deletes it for the others, and the next one to start creates a new stream with a new audience.

The `SsfStreamClient` bean gives access to the whole stream management API (SSF 1.0, section 8.1):

```java
streamClient.getStreams();
streamClient.updateStatus(streamId, SsfStreamStatus.PAUSED, "maintenance");
streamClient.addSubject(streamId, Map.of("format", "email", "email", "user@example.com"), true);
streamClient.requestVerification(streamId, "my-state");
```

The identifier of the current stream is available from the `SsfReceiverStream` bean. To verify the
stream, request the verification through the `SsfStreamVerification` bean: it generates the `state`
and rejects a verification event that echoes another state, or names another stream, with
`invalid_state` / `invalid_request`:

```java
streamVerification.requestVerification(streamClient, receiverStream.getStreamId());
```

The answer is waited for 5 minutes (`SsfStreamVerification.setPendingStateLifetime`). The states are
kept in memory: with several instances the verification event may be pushed to another instance than
the one that asked, which accepts it unless it waits for an answer of its own.

## Several transmitters

The settings at `easyssf.receiver.*` implicitly configure one transmitter, named `default`. An application that
receives events from several transmitters, several identity providers, or OAuth authorizationsServers for instance, 
configures the others under `easyssf.receiver.transmitters.<name>.*`, each with the same settings a transmitter has
(issuer, metadata and JWK Set URLs, audience, delivery method, push header, poll, stream, token
credentials, SET validation) and each complete on its own, nothing is inherited from the default one:

```yaml
easyssf:
  receiver:
    transmitter-issuer: https://idp.example/realms/employees       # the default transmitter, push
    push:
      expected-auth-header: Bearer ${EMPLOYEES_PUSH_SECRET}
    transmitters:
      customers:                                                   # a second one, polled
        transmitter-issuer: https://idp.example/realms/customers
        delivery-method: poll
        stream:
          management: receiver
        oauth2:
          token-uri: https://idp.example/realms/customers/protocol/openid-connect/token
          client-id: my-receiver
          client-secret: ${CUSTOMERS_RECEIVER_CLIENT_SECRET}
```

- The `iss` claim of a SET selects the transmitter that verifies it, so one push endpoint serves all
  of them; each transmitter authenticates with its own `expected-auth-header`. Polled transmitters
  are polled independently. To give every transmitter a push endpoint of its own, see
  [An endpoint per transmitter](#an-endpoint-per-transmitter).
- The beans (`SsfStreamClient`, `SsfReceiverStream`, `SsfPoller`, ...) belong to the default
  transmitter, so replacing them works as before. The `SsfRemoteTransmitters` bean holds every transmitter
  by name and by issuer, with its stream client, stream, registrar and poller; `SsfRemoteTransmitterCustomizer`
  beans customize transmitters before they are built. Only named transmitters, without a default one,
  are fine as well.
- Each transmitter is responsible for its own issuer only, see [Tenants](#tenants). Handlers see the
  issuer in `eventContext.eventToken().iss()` and the issuers the transmitter is responsible for in
  `eventContext.subjectIssuers()`. The metrics carry a `transmitter` tag with the name of the
  transmitter, and the health indicator lists every transmitter under its name.
- Dedup, the database, metrics, HTTP timeouts, the push endpoint path and the resource server and
  OIDC client integrations are shared by all transmitters.

### Tenants

An application whose tenants log in with an identity provider each configures one transmitter per
tenant. A SET is verified with the keys, the audience and the push header of the transmitter its
`iss` names, and it only takes effect on the sessions and access tokens of that issuer: the
identity provider of a tenant cannot end the sessions or revoke the tokens of the users of
another, whatever subject its event names. That holds for the identifiers that name an issuer
(`iss_sub`), where an event that names another one is ignored with a warning, and for those that
name none (`email`, `phone_number`, `opaque`, `scim`, a session identifier), which are only
compared with the sessions whose ID token has the `iss` of the transmitter.

If the transmitter of a tenant is not the issuer of its tokens, name the issuers it is responsible for
besides its own:

```yaml
easyssf:
  receiver:
    transmitters:
      acme:
        transmitter-issuer: https://ssf.acme.example
        subject-issuers: https://login.acme.example
```

The same property serves tenants that have an identity provider each but share one transmitter:
configure that transmitter once and list the issuers of the tenants.

```yaml
easyssf:
  receiver:
    transmitter-issuer: https://ssf.example
    subject-issuers:
      - https://login.acme.example
      - https://login.globex.example
```

Such a transmitter has to say which tenant it means, by naming the issuer in the subject: an
`iss_sub` identifier, or a session together with its user.

- An identifier that names no issuer (an email address, a session identifier alone) is compared
  with the sessions of all the listed issuers, so the same email address in two tenants ends the
  sessions of both users.
- Access tokens are not revoked by such an identifier at all: the revocation is recorded at the
  issuer of the transmitter, which none of the tokens carries.
- The `tenant` member of a complex subject is not interpreted.

Not covered are tenants that share an identity provider and have a transmitter or a stream each.
Two transmitters cannot have the same issuer, and where they have issuers of their own and list the
shared one in `subject-issuers`, each of them reaches the users of every tenant: the `iss` of a
session or token does not tell the tenant.

With `easyssf.receiver.push.endpoints=per-transmitter` every tenant also pushes to an endpoint of its
own, which takes the header and the SETs of that tenant only, see
[An endpoint per transmitter](#an-endpoint-per-transmitter).

Your own handlers get no such protection for free: compare what the subject names with
`eventContext.subjectIssuers()` before acting on it. The transmitters are those of the
configuration; adding one for a new tenant needs a restart.

## Keeping state in the database

By default the receiver remembers in memory which SETs it processed and which sessions and subjects
were revoked. That state is lost on restart and not shared between instances.

If the application has a `JdbcTemplate` (with `spring-boot-starter-jdbc`, Spring Data JDBC or JPA),
the state is kept in its database instead, without further configuration:

| Table | Store | Content |
|---|---|---|
| `EASYSSF_PROCESSED_SET` | `JdbcSsfJtiDedupStore` | the SETs that were processed or are being processed (`STATE`), forgotten after `easyssf.receiver.dedup.retention` (7 days) |
| `EASYSSF_REVOCATION` | `JdbcSsfTokenRevocationStore` | revoked sessions and subjects, per issuer, removed after `easyssf.receiver.resource-server.revocation-ttl` |
| `EASYSSF_POLL_ACK` | `JdbcSsfPollAckStore` | acknowledgements and error reports a polling receiver owes its transmitter until a poll request carried them, forgotten after `easyssf.receiver.jdbc.ack-retention` (7 days) |

- **Tables**: in an embedded database (H2, HSQLDB, Derby) the tables are created on startup, and
  columns a newer release added to an existing table as well. For any other database create them with
  your migration tool: the
  [`migration/`](../easyssf-receiver-jdbc/src/main/resources/org/easyssf/receiver/jdbc/migration)
  scripts (`classpath:org/easyssf/receiver/jdbc/migration/`, one per release that changed the schema,
  named for Flyway, plain SQL for Liquibase and others) keep an installation current from release to
  release, [`schema.sql`](../easyssf-receiver-jdbc/src/main/resources/org/easyssf/receiver/jdbc/schema.sql)
  is the current schema for a fresh one. Or set `easyssf.receiver.jdbc.initialize-schema=always` to have
  the receiver create missing tables and apply column upgrades. If a table or a column is missing
  the application fails on startup with the statements to run, rather than on the first event. The
  stores use plain SQL (`VARCHAR`,
  `BIGINT`, no vendor syntax; a result limit is applied by the JDBC driver) and are tested on H2,
  PostgreSQL, MySQL and MariaDB.
- **MySQL and MariaDB** need exact identifier comparisons. For example, `order-A` and `order-a`
  are distinct event IDs (RFC 7519, section 4.1.7). The receiver configures new tables automatically.
  For existing tables, even with `initialize-schema=always`, or after running `schema.sql` manually,
  run
  [`schema-mysql.sql`](../easyssf-receiver-jdbc/src/main/resources/org/easyssf/receiver/jdbc/schema-mysql.sql)
  or
  [`schema-mariadb.sql`](../easyssf-receiver-jdbc/src/main/resources/org/easyssf/receiver/jdbc/schema-mariadb.sql)
  once with your table prefix. Schedule the rebuild before restarting the receiver. Use the MariaDB
  driver for MariaDB. The stores check Unicode storage and exact comparisons at startup and fail if
  the table is incompatible. The scripts use `utf8mb4_0900_bin` on MySQL and `utf8mb4_nopad_bin` on
  MariaDB to preserve case, accents, trailing spaces and distinct Unicode sequences.
- **Several instances**: a SET is claimed before its handlers run and marked processed afterwards. An
  instance that receives a SET another one is handling leaves it for the transmitter's redelivery,
  neither handling nor acknowledging it, so a handler failure on the first instance is not masked by
  an acknowledgement of the second. The claim is renewed every third of
  `easyssf.receiver.dedup.lease` (60 seconds) while the handlers run; a claim that was not renewed
  for the lease counts as abandoned by a crashed instance and the SET is handled again. The guarantee
  is therefore at-least-once processing with concurrent deliveries suppressed, not exactly once:
  handlers stay idempotent and key their side effects by `eventContext.idempotencyKey()`, the issuer
  and the `jti` joined with `::`. With several transmitters whose issuers you do not choose, key by
  the two apart: the joined text is the same for the issuer `https://a` with the `jti` `b::c` and
  the issuer `https://a::b` with the `jti` `c`.
- **Upgrading from a release before 0.10.0**: the tables have no versions yet. With
  `initialize-schema` `embedded` or `always` the receiver brings them to where 0.9.0 left them (a
  missing table, the column `STATE`, `PROCESSED_AT` renamed to `STATE_CHANGED_AT`), notes that as
  version 1 and applies what came after. By hand: from 0.1.0 or 0.2.0 run
  `migration/V0_3_0__dedup_state_and_poll_acks.sql`, from 0.3.0 or earlier
  `migration/V0_4_0__state_changed_at.sql`, then the numbered scripts from `V2` on; `V1` creates what
  such a database has and is skipped.
- **Opting out**: `easyssf.receiver.jdbc.enabled=false` keeps the state in memory although the
  application has a database. Your own `SsfJtiDedupStore`, `SsfTokenRevocationStore` or
  `SsfPollAckStore` bean takes precedence in any case.
- **Cleanup**: expired rows are deleted when a store is written to (the SET table at most once a
  minute) and every `easyssf.receiver.jdbc.cleanup-interval` (15 minutes) by `JdbcSsfStoreCleanup`
  on a thread of its own; `easyssf.receiver.jdbc.cleanup-interval=0` turns the periodic cleanup off.
  The stores offer `purgeExpired()` to do it from your own scheduler.
- **Cost**: a resource server checks every access token with one query on the primary key of
  `EASYSSF_REVOCATION`.
- **Statements of your own**: the stores hold no SQL. Every statement is a method of
  `SsfReceiverJdbcStatements` with the statement of the library as its default, and a bean of that
  type that overrides a method changes that statement: a hint for the optimizer on
  `revocationSelect`, which runs for every request a resource server checks, or a table that is
  partitioned. What a statement has to keep is written at each method: the parameters in their
  order, the columns a query returns, and the conditions of an update, by which the stores tell
  whether a claim still is theirs. A bean that names another table prefix than
  `easyssf.receiver.jdbc.table-prefix` is on its own with creating those tables.
- The stores live in `easyssf-receiver-jdbc` and have no Spring dependency: `SsfJdbcOperations` runs
  their SQL, over a `DataSource` (`DataSourceSsfJdbcOperations`) or, in Spring Boot, the `JdbcTemplate`
  of the application, so its transactions and exception translation apply.
- The stores use plain SQL (timestamps are stored as milliseconds since the epoch) and were tested
  with H2, PostgreSQL, MySQL and MariaDB. The revocation table is only used by resource servers. Sessions of an
  OIDC client are not affected, see `SsfSessionTerminator`.

## Sizing

This section lists what limits a receiver under load and which settings change those limits. The
numbers are rough: they were measured on one core of a current laptop, with the in-memory stores and
a handler that does nothing. Your handlers and the network to the transmitter add to them.

### Throughput

The receiver needs about 50 µs to verify a SET (`RS256`, a 2048-bit key), check it for a duplicate
and call the handlers. That is some 20,000 SETs per second on one thread. With the stores in the
database, every SET also costs the statements of the duplicate check, and those of a revocation if
it is one, so the database sets the pace.

- The receiver handles the SETs of a poll one after the other, and it handles a pushed SET before it
  answers the push with `202`. A slow handler therefore delays the delivery: the transmitter waits
  for the answer, and a poll does not fetch the next SETs until the handler returns. If a handler
  has slow work to do, a call to another system for instance, let it pass the work on and return.
- A push carries one SET, so the transmitter decides how many arrive at a time. The web server
  handles the requests in parallel on its threads.
- A poll fetches `poll.max-events` (100) SETs per request and makes at most 100 requests in a row,
  which is 10,000 SETs with the defaults. Then it waits `poll.interval` (30 seconds) or, with long
  polling, asks again at once. If the transmitter holds more SETs than that for long, raise
  `poll.max-events` if the transmitter accepts a larger value, shorten the interval or use long
  polling.
- The receiver acknowledges SETs with its next request, at most 1000 per request.

### Memory without a database

- **Processed SETs**: the receiver remembers the last `dedup.capacity` (10,000) `jti` values. When
  more SETs arrive before the oldest ones are delivered again, it forgets the oldest, and a SET the
  transmitter delivers again after that is handled a second time. Handlers have to be idempotent
  anyway. Set the capacity to the number of SETs you expect within the time the transmitter retries,
  or keep the state in the database, which remembers SETs for `dedup.retention` (7 days).
- **Revocations** (resource server): one entry per revoked session and per revoked user, kept for
  `resource-server.revocation-ttl` (24 hours). That is about as many entries as `session-revoked`
  events arrive in a day. Expired entries are removed at most once a minute.
- **Pending acknowledgements**: the SETs that were handled since the last request. There are only a
  few of them unless the transmitter cannot be reached.

### Cost per request of your application

- **Resource server**: every request with an access token asks the revocation store once. In memory
  that is a lookup in a map. With the store in the database it is one `SELECT` by the primary key of
  the table, and it runs for every API request. Give the connection pool and the database the
  capacity for it, or provide your own `SsfTokenRevocationStore` with a cache in front if you can
  accept the delay of the cache.
- **OIDC client**: nothing per request. An event that names a session or a user by `iss_sub` looks
  up the sessions with that `sid` or `sub`. An event that names the user by `email`, `phone_number`
  or a `scim` resource is compared with every session of the instance, and so is every event if you
  provide your own `SsfSessionMatcher`. That takes about 30 ms with 100,000 sessions.

### Several instances

A pushed SET reaches one instance, and a polled SET reaches the instance that polled. The
revocations and processed SETs an instance keeps in memory are known to that instance only, and so
are the sessions of its servlet container. If you run more than one instance, keep the state in the
database. For an OIDC client, also keep the sessions in a store all instances share: with Spring
Session the starter terminates them there, see
[Sessions in Spring Session](#sessions-in-spring-session); for another store provide a
`SsfSessionTerminator`.

### Threads

The receiver starts few threads of its own: one for each transmitter it polls, one that registers
a stream at startup, one that renews the claims of SETs whose handlers are still running, one that
ends HTTP requests that take too long, and one that purges the tables. Where they come from is
decided in one place, `SsfReceiverThreads`, which has a method for each with what the receiver does
by default. An application that manages its threads declares a bean and overrides what it cares for:

```java
@Bean
SsfReceiverThreads ssfReceiverThreads() {
    return new SsfReceiverThreads() {
        @Override
        public ThreadFactory poller() {
            return Thread.ofVirtual().name("easyssf-receiver-poller").factory();
        }
    };
}
```

A `SsfRemoteTransmitterCustomizer` still has the last word for one transmitter. The threads a push
arrives on are those of the web server.

## Calling the transmitter

Stream management and polling call the transmitter and usually need an access token:

```yaml
easyssf:
  receiver:
    oauth2:                                   # client credentials grant
      token-uri: https://idp.example/realms/demo/protocol/openid-connect/token
      client-id: my-receiver
      client-secret: ${SSF_RECEIVER_CLIENT_SECRET}
      scopes: ssf.read, ssf.manage
    # or, for transmitters that hand out long-lived tokens:
    # transmitter-access-token: ${SSF_TRANSMITTER_TOKEN}
```

For anything else provide a `SsfAccessTokenProvider` bean. Metadata and JWK Set are fetched
without authentication.

An authorization server that authenticates its clients with a signed JWT (`private_key_jwt`, OpenID
Connect Core 1.0, section 9 and RFC 7523) gets one signed with the private key of the receiver:

```yaml
easyssf:
  receiver:
    oauth2:
      token-uri: https://idp.example/realms/demo/protocol/openid-connect/token
      client-id: my-receiver
      client-authentication-method: private-key-jwt
      private-key-jwt:
        private-key: file:/etc/ssf/receiver.key   # RSA or EC, PEM; a location or the PEM content
        key-id: receiver-2026                     # optional, the kid of the key in the client's JWK Set
```

- Every token request carries a new JWT that is valid for a minute, with the client id as `iss` and
  `sub` and the token endpoint as `aud`; set `private-key-jwt.audience` for an authorization server
  that expects its issuer there.
- The algorithm follows the key: `RS256` for an RSA key, `ES256`, `ES384` or `ES512` by the curve of
  an EC key. `private-key-jwt.algorithm` selects another one for an RSA key, such as `PS256`.
- Register the public key, as a certificate or a JWK Set, with the client at the authorization server.
- Prefer an RSA key of 3072 bits or more or an EC key of the curve P-384. A key of the curve P-256
  works, with a warning in the log: `ES256` is being deprecated for JOSE.
- The JWT has the `typ` header `JWT` and the claims `iat`, `nbf` and `exp`. An authorization server
  whose clock is behind the receiver's by more than it tolerates refuses it as not yet valid.

An authorization server that has a certificate registered for the client and finds it by its
thumbprint, not by a `kid`, needs the certificate next to the key: the JWT then names it in the
`x5t#S256` header (RFC 7515, section 4.1.8). Microsoft Entra ID is one, see its
[certificate credentials](https://learn.microsoft.com/en-us/entra/identity-platform/certificate-credentials),
which also ask for `PS256`:

```yaml
easyssf:
  receiver:
    oauth2:
      token-uri: https://login.microsoftonline.com/<tenant-id>/oauth2/v2.0/token
      client-id: <application-id>
      scopes: <application-id-uri-of-the-transmitter>/.default
      client-authentication-method: private-key-jwt
      private-key-jwt:
        private-key: file:/etc/ssf/receiver.key   # RSA
        certificate: file:/etc/ssf/receiver.crt   # the one uploaded to the app registration, PEM
        algorithm: PS256
```

The application does not start with a certificate that is not the one of the private key.

Where the platform issues a JWT for the workload, such as the projected service account token of a
Kubernetes pod, and the authorization server federates with the issuer of the platform, the receiver
authenticates with that JWT instead of one it signs (RFC 7523, section 2.2):

```yaml
easyssf:
  receiver:
    oauth2:
      token-uri: https://idp.example/realms/demo/protocol/openid-connect/token
      client-id: my-receiver                      # optional, if the assertion tells the client
      client-authentication-method: client-assertion
      client-assertion:
        file: /var/run/secrets/tokens/ssf-receiver
```

- The file is read for every token request, as the platform replaces the token before it expires.
  The audience and lifetime of the token are those the platform was asked for, for Kubernetes in the
  `serviceAccountToken` projection of the pod.
- Without `client-assertion.file` the JWT comes from the `SsfClientAssertionProvider` bean of the
  application, for a platform that hands it out in another way (a metadata service, an agent):

  ```java
  @Bean
  SsfClientAssertionProvider ssfClientAssertionProvider(WorkloadIdentity identity) {
      return () -> identity.tokenFor("https://idp.example/realms/demo");
  }
  ```

  The bean serves the default transmitter. A transmitter under `easyssf.receiver.transmitters` reads
  a file, or gets its token provider from a `SsfRemoteTransmitterCustomizer`.

An authorization server that authenticates its clients with mutual TLS (RFC 8705, `tls_client_auth`
or `self_signed_tls_client_auth`) gets the client certificate of the receiver from an
[SSL bundle](https://docs.spring.io/spring-boot/reference/features/ssl.html) instead of a secret:

```yaml
spring:
  ssl:
    bundle:
      pem:
        ssf-receiver:
          keystore:
            certificate: file:/etc/ssf/receiver.crt
            private-key: file:/etc/ssf/receiver.key
          # truststore.certificate: … if the servers are not trusted by the JDK
easyssf:
  receiver:
    http:
      ssl:
        bundle: ssf-receiver
    oauth2:
      token-uri: https://mtls.idp.example/realms/demo/protocol/openid-connect/token
      client-id: my-receiver
      client-authentication-method: tls-client-auth
```

- The token request then carries `client_id` and no secret. For `token-uri` take the
  `token_endpoint` of the `mtls_endpoint_aliases` if the authorization server publishes them
  (RFC 8705, section 5).
- The bundle applies to every call of the receiver, with the `RestClient` and the HTTP client of the
  JDK alike, so an access token bound to the certificate (RFC 8705, section 3) is accepted at the
  stream management and poll endpoints. It is also the way to trust a private CA without mutual TLS.
- The transmitters under `easyssf.receiver.transmitters` share the bundle; a server that asks for a
  client certificate gets it. The bundle is read at startup, a renewed certificate needs a restart.

All calls to the transmitter go through the `SsfHttpClient` bean:

- If the application has a `RestClient.Builder` (`spring-boot-starter-restclient`), the calls are
  made with a `RestClient` built from it. They then use the HTTP client library, the
  `spring.http.clients.*` settings (redirects, and the SSL bundle unless
  `easyssf.receiver.http.ssl.bundle` names one) and the `RestClientCustomizer`s of the
  application, and are observed like its other HTTP calls (`http.client.requests` metric, tracing).
  `easyssf.receiver.http.use-rest-client=false` switches this off.
- Otherwise the HTTP client of the JDK is used.
- Timeouts: `easyssf.receiver.http.connect-timeout` / `read-timeout` if set, else
  `spring.http.clients.connect-timeout` / `read-timeout` (for the `RestClient`), else 5 seconds.
- Provide your own `SsfHttpClient` bean for anything else.

## Metrics

If the application has a Micrometer `MeterRegistry` (for example with
`spring-boot-starter-actuator`), the receiver records:

| Meter | Type | Tags |
|---|---|---|
| `easyssf.receiver.sets` | counter | `transmitter` (the name of the transmitter, `default` for the one at `easyssf.receiver.*`, `unknown` for a rejected SET whose `iss` is none of the transmitters), `delivery` (`push`, `poll`), `outcome` (`handled`, `duplicate`, `invalid`, `unauthenticated`, `unavailable`, `failed`, `in_progress`) |
| `easyssf.receiver.events` | counter | `transmitter`, `delivery`, `event` (for example `CaepSessionRevoked`) |
| `easyssf.receiver.poll` | timer | `transmitter`, `outcome` (`success`, `failure`) |
| `easyssf.receiver.poll.pending-acks` | gauge | `transmitter`; acknowledgements and error reports waiting for the next poll request, see [POLL delivery](#poll-delivery) |

Switch it off with `easyssf.receiver.metrics.enabled=false`, or provide your own `SsfReceiverMetrics` bean.

## Health

With Spring Boot Actuator the receiver contributes the health indicator `easyssf`
(`/actuator/health/easyssf`), from what it already knows; it never calls the transmitter for it:

| Status | When |
|---|---|
| `UP` | The transmitter was reached: its metadata was retrieved (PUSH) or the last poll succeeded (POLL), and the stream, if it is looked up or managed, is registered. |
| `DOWN` | The last poll failed, or the stream cannot be used (it was created with another issuer). |
| `UNKNOWN` | No contact with the transmitter yet. The application starts without it. |

The details name the transmitter, the delivery method, whether the metadata was retrieved, the stream and
its registration state, and for POLL the last poll, the last successful poll and the error of the last
poll. With [several transmitters](#several-transmitters) the details of each are listed under its
name, with its own status. Switch it off with `management.health.easyssf.enabled=false`.

## Configuration

| Property | Default | |
|---|---|---|
| `easyssf.receiver.enabled` | `true` | Switches the receiver off entirely when `false`. |
| `easyssf.receiver.transmitter-issuer` | | Issuer of the transmitter, must match `iss` of every SET. An `https` URL without query or fragment; `http` only on loopback addresses or with `allow-insecure-http`. Required unless transmitters are configured by name. |
| `easyssf.receiver.transmitters.<name>.*` | | Further transmitters, see [Several transmitters](#several-transmitters): every property of a transmitter, from `transmitter-issuer` to `set-validation.*`, under its name. |
| `easyssf.receiver.transmitter-metadata-url` | derived | By default `<host>/.well-known/ssf-configuration<issuer-path>` (SSF 1.0, section 7.2), falling back to `<issuer>/.well-known/ssf-configuration`. |
| `easyssf.receiver.transmitter-jwks-url` | from metadata | Skips metadata discovery when set. Without stream management nothing else retrieves the metadata then, so the `critical_subject_members` of the transmitter are not known and not checked. |
| `easyssf.receiver.allow-insecure-http` | `false` | Accepts `http` for the transmitter issuer, the endpoints it publishes and the poll endpoint on any host, with a warning on startup. For development only. |
| `easyssf.receiver.expected-audience` | | Every SET must contain it in `aud`. Without it the audience of the stream the receiver registers or looks up (`stream.management=receiver`, `stream.id`) is required instead, once the stream is known. One of the two, or `set-validation.allow-any-audience`, is required: a receiver that cannot know the audience of its SETs does not start. |
| `easyssf.receiver.subject-issuers` | | Issuers the transmitter is responsible for besides its own: its events only take effect on the sessions and access tokens of users of these issuers, see [Tenants](#tenants). To set when the transmitter is not the identity provider that issues the tokens. |
| `easyssf.receiver.delivery-method` | `push` | `push` or `poll`. |
| `easyssf.receiver.understood-subject-members` | `user, session, device, application, tenant, org_unit, group` | The members of a complex subject the application interprets; a SET with a member the transmitter declared critical that is not listed is rejected. |
| `easyssf.receiver.event-aliases.*` | | Aliases for event type URIs, e.g. `AcmeLogin: https://events.acme.example/login`, usable wherever an event type is named. |
| `easyssf.receiver.http.use-rest-client` | `true` | Call the transmitter with the `RestClient` of the application if it has a `RestClient.Builder`. |
| `easyssf.receiver.http.connect-timeout` / `read-timeout` | `5s` | Calls to the transmitter. Unset, `spring.http.clients.*` applies to the `RestClient` before the 5 seconds do. |
| `easyssf.receiver.http.user-agent` | default of the HTTP client | `User-Agent` header for calls to the transmitter. |
| `easyssf.receiver.http.max-response-size` | `4MB` | Largest response body accepted from the transmitter (metadata, JWK Set, stream configuration, poll response); a larger one fails the call. |
| `easyssf.receiver.http.ssl.bundle` | | Name of the SSL bundle (`spring.ssl.bundle.*`) for calls to the transmitter and the token endpoint: trust material and, for mutual TLS, the client certificate. Unset, `spring.http.clients.ssl.bundle` applies to the `RestClient` and the default of the JDK otherwise. |
| `easyssf.receiver.transmitter-access-token` | | Static access token for stream management and polling. |
| `easyssf.receiver.oauth2.client-registration` | | Name of a client registration under `spring.security.oauth2.client.registration` whose token endpoint, client id and client secret the receiver uses, in place of the three properties below; what is set there besides wins. The scopes are not taken over. Needs `spring-security-oauth2-client`. |
| `easyssf.receiver.oauth2.token-uri` | | Token endpoint for the client credentials grant. `https`, or `http` on the loopback interface, unless `allow-insecure-http` is set: the client secret or assertion is sent there. |
| `easyssf.receiver.oauth2.client-id` / `client-secret` | | No secret with `private-key-jwt`, `client-assertion` and `tls-client-auth`; the client id is optional with `client-assertion`. |
| `easyssf.receiver.oauth2.scopes` | | |
| `easyssf.receiver.oauth2.client-authentication-method` | `basic` | `basic` (`client_secret_basic`), `post` (`client_secret_post`), `private-key-jwt` (a JWT signed with `private-key-jwt.private-key`), `client-assertion` (a JWT of the platform, from `client-assertion.file` or a `SsfClientAssertionProvider` bean) or `tls-client-auth` (RFC 8705, with the client certificate of `easyssf.receiver.http.ssl.bundle`). |
| `easyssf.receiver.oauth2.private-key-jwt.private-key` | | RSA or EC private key in PEM format to sign the client assertion with: a location (`file:`, `classpath:`) or the PEM content. |
| `easyssf.receiver.oauth2.private-key-jwt.private-key-password` | | Password of an encrypted private key. |
| `easyssf.receiver.oauth2.private-key-jwt.key-id` | | `kid` header of the client assertion. |
| `easyssf.receiver.oauth2.private-key-jwt.certificate` | | Certificate of the private key in PEM format, a location or the PEM content: the client assertion names it in its `x5t#S256` header, for an authorization server that finds the key by its certificate, such as Microsoft Entra ID. |
| `easyssf.receiver.oauth2.private-key-jwt.algorithm` | by the key | `RS256` for an RSA key, `ES256`, `ES384` or `ES512` for an EC key; `RS384`, `RS512`, `PS256`, `PS384` or `PS512` can be set for an RSA key. |
| `easyssf.receiver.oauth2.private-key-jwt.audience` | the token endpoint | `aud` of the client assertion. |
| `easyssf.receiver.oauth2.client-assertion.file` | | File with the JWT to authenticate with, read for every token request, such as a projected Kubernetes service account token. |
| `easyssf.receiver.oauth2.expiry-safety-window` | `30s` | How long before its expiry an access token is renewed, at most a quarter of its lifetime. |
| `easyssf.receiver.oauth2.additional-parameters.*` | | Form parameters sent with the token request in addition to the grant. |
| `easyssf.receiver.stream.management` | `transmitter` | `receiver` makes the application create or update its stream on startup. |
| `easyssf.receiver.stream.id` | | Stream created at the transmitter, looked up on startup. |
| `easyssf.receiver.stream.events-requested` | `CaepSessionRevoked`, `CaepCredentialChange` | For a stream managed by the receiver. |
| `easyssf.receiver.stream.description` | | For a stream managed by the receiver. |
| `easyssf.receiver.stream.delete-on-shutdown` | `false` | For a stream managed by the receiver. Single instance only: the stream is shared, see [Stream management](#stream-management). |
| `easyssf.receiver.poll.endpoint-url` | from the stream | Held to the same `https` rule as the transmitter issuer. |
| `easyssf.receiver.poll.auto-startup` | `true` | |
| `easyssf.receiver.poll.interval` | `30s` | |
| `easyssf.receiver.poll.initial-delay` | `1s` | |
| `easyssf.receiver.poll.max-events` | `100` | SETs per request. |
| `easyssf.receiver.poll.allow-empty-response` | `false` | Takes a poll response with an empty body or without the `sets` member for a response without SETs. RFC 8936, section 2.3 requires an empty `sets` object, so such an answer fails the poll by default; only for a transmitter that does not follow the RFC there, with a warning when it first happens. A `sets` member that is not a JSON object fails the poll in any case. |
| `easyssf.receiver.poll.long-polling` | `false` | Keep one request outstanding that the transmitter holds until SETs are available, instead of polling every `interval`. |
| `easyssf.receiver.poll.long-polling-hold` | `30s` | How long the transmitter holds a long poll request, agreed with it; the request waits that long plus a margin. |
| `easyssf.receiver.poll.rate-limit.fallback-backoff` | | Pause after a `429` without `Retry-After`; unset, the next poll comes at the regular interval. |
| `easyssf.receiver.poll.rate-limit.max-backoff` | `5m` | Longest pause a `Retry-After` header or the fallback can cause. |
| `easyssf.receiver.metrics.enabled` | `true` | |
| `easyssf.receiver.set-validation.accepted-algorithms` | `RS256`, `RS384`, `RS512`, `PS256`, `PS384`, `PS512`, `ES384`, `ES512` | JWS algorithms accepted for SETs. `ES256`, `ES256K`, `EdDSA` and `Ed25519` are on 256-bit elliptic curves, which are being deprecated for JOSE: they are accepted only when listed, with a warning in the log. |
| `easyssf.receiver.set-validation.min-rsa-key-size` | `2048` | `0` disables the check. Set `3072` where the transmitter signs with such a key. |
| `easyssf.receiver.set-validation.require-type-header` | `true` | Requires `typ: secevent+jwt`. |
| `easyssf.receiver.set-validation.subject-compatibility` | `strict-ssf-1-0` | Requires the top-level `sub_id` claim of SSF 1.0. `legacy` accepts SETs of transmitters following earlier drafts, which put the subject into the event. |
| `easyssf.receiver.set-validation.clock-skew` | `60s` | Tolerance for `iat` in the future. |
| `easyssf.receiver.set-validation.allow-any-audience` | `false` | Accepts SETs whatever their `aud` when neither `expected-audience` nor a registered or looked-up stream tells the audience, with a warning on startup. SETs the transmitter issued for other receivers are then accepted as well; only for a transmitter that sends no `aud`. |
| `easyssf.receiver.push.enabled` | `true` | |
| `easyssf.receiver.push.endpoint-path` | `/ssf/push` | |
| `easyssf.receiver.push.endpoints` | `shared` | `shared`: one push endpoint for all transmitters at `endpoint-path`. `per-transmitter`: one for each transmitter that delivers by push, at `endpoint-path` followed by its name (`/ssf/push/default`, `/ssf/push/<name>`), which checks the header of that transmitter before it reads the body and only accepts its SETs. `both`: all of them. See [An endpoint per transmitter](#an-endpoint-per-transmitter). |
| `easyssf.receiver.push.expected-auth-header` | | Exact `Authorization` header value the transmitter must send. |
| `easyssf.receiver.push.delivery-endpoint-url` | | How the transmitter reaches the push endpoint, for a stream managed by the receiver. |
| `easyssf.receiver.push.security.enabled` | `true` | Dedicated `SecurityFilterChain` for the push endpoint. |
| `easyssf.receiver.dedup.enabled` | `true` | |
| `easyssf.receiver.dedup.capacity` | `10000` | Size of the in-memory `jti` store. |
| `easyssf.receiver.dedup.retention` | `7d` | How long the JDBC store remembers a processed SET. |
| `easyssf.receiver.dedup.lease` | `60s` | How long a SET counts as being handled by the instance that claimed it without renewing the claim, which it does every third of this time while its handlers run. |
| `easyssf.receiver.jdbc.enabled` | `true` | Keep state in the database if the application has a `JdbcTemplate`. |
| `easyssf.receiver.jdbc.initialize-schema` | `embedded` | When the tables are created and brought to the schema of the release by its numbered migrations: `embedded` for embedded databases only, `always` or `never`. With `never` the application stops if a table is missing or the version table says the tables are behind. |
| `easyssf.receiver.jdbc.table-prefix` | `EASYSSF_` | Prefix of the table names. |
| `easyssf.receiver.jdbc.cleanup-interval` | `15m` | How often expired rows are purged; `0` turns it off. |
| `easyssf.receiver.jdbc.ack-retention` | `7d` | How long the JDBC store keeps a poll acknowledgement no request managed to deliver. |
| `easyssf.receiver.jdbc.ack-delete-batch-size` | `100` | How many delivered acknowledgements one `DELETE` of the JDBC store removes at once. |
| `easyssf.receiver.resource-server.enabled` | `true` | |
| `easyssf.receiver.resource-server.event-types` | `CaepSessionRevoked` | Events that revoke access tokens. `CaepSessionRevoked` revokes the tokens of the session its subject names; every other event revokes all tokens of the user issued before it, even if its subject names a session as well. |
| `easyssf.receiver.resource-server.revocation-ttl` | `24h` | At least the maximum lifetime of the tokens it guards. |
| `easyssf.receiver.oidc-client.enabled` | `true` | |
| `easyssf.receiver.oidc-client.event-actions.<event>` | `CaepSessionRevoked: terminate-session`, `CaepCredentialChange: logout-user` | What an event does to the local sessions: `terminate-session` (the session it names, or all sessions of the user if it names none), `logout-user` (all sessions of the user), `require-authentication` (the login is taken out of the session, which stays), `log` (logged, nothing ended), `ignore`, or the name of a `SsfEventAction` bean of the application. Entries add to the defaults. |
| `easyssf.receiver.oidc-client.session-event-types` | | Deprecated, use `event-actions`. Events that terminate the session (or user sessions) of their subject; if set, it replaces the events mapped to `terminate-session`. |
| `easyssf.receiver.oidc-client.user-event-types` | | Deprecated, use `event-actions`. Events that terminate all sessions of their subject's user; if set, it replaces the events mapped to `logout-user`. |
| `easyssf.receiver.oidc-client.scim-attribute-claims.*` | `externalId: sub`, `id: sub`, `userName: preferred_username` | Attributes of the `scim` subject of a SCIM Event and the claim of the logged-in user each is compared with. |

Beans you can replace: `SsfSetVerifier`, `SsfTransmitterMetadataResolver`, `SsfJtiDedupStore`,
`SsfTokenRevocationStore`, `SsfRevokedTokenValidator`, `SsfSessionTerminator`, `SsfSessionMatcher`,
`SsfPrincipalNameResolver`,
`SsfAccessTokenProvider`, `SsfClientAssertionProvider`, `SsfStreamClient`, `SsfStreamRegistrar`, `SsfPoller`, `SsfReceiverMetrics`,
`SsfHttpClient`, `SsfPushHandler`.

## Not included (yet)

- WebFlux applications.
