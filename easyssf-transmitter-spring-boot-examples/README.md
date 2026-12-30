# Examples

The examples:

- an application that is an SSF transmitter and nothing else;
- a [Spring Authorization Server](https://docs.spring.io/spring-authorization-server/reference/overview.html)
  that is an SSF transmitter, and a web application that logs users in with it and ends their
  sessions when it says so;
- a web application that does the same and passes the events on to the services behind it, as a
  transmitter of its own;
- an application with a transmitter for each of its tenants;
- a trust domain authority that tells its relying parties what happens to its workloads, with the
  events of the OpenID WISE profile.

No Docker, no Keycloak: Spring Boot applications on one machine. Not published, like the transmitter
they show.

| | Port | |
|---|---|---|
| [`example-transmitter/`](example-transmitter) | 9003 | The place to start: a Spring Boot application with the starter, one receiver and a database. Stands on its own, see [Just a transmitter](#just-a-transmitter). |
| [`example-authorization-server/`](example-authorization-server) | 9000 | Spring Authorization Server with [`easyssf-transmitter-spring-boot-starter`](../easyssf-transmitter-spring-boot-starter). Tells its clients when a session ends and when a password changes. |
| [`example-oauth2-client/`](example-oauth2-client) | 9001 | Web application with Spring Security OAuth 2.0 Client and [`easyssf-receiver-spring-boot-starter`](../easyssf-receiver-spring-boot-starter). Ends the local session on those events. |
| [`example-relay/`](example-relay) | 9004 | Web application that is a receiver and a transmitter: it hears from the authorization server, or from Keycloak, and tells the services behind it. See [Receiver and transmitter in one](#receiver-and-transmitter-in-one). |
| [`example-multi-tenant-transmitter/`](example-multi-tenant-transmitter) | 9002 | One application, a transmitter for each tenant, added and removed while it runs. Stands on its own, see [Several tenants](#several-tenants). |
| [`example-wise-transmitter/`](example-wise-transmitter) | 9005 | A transmitter for workload identity events, as the OpenID WISE profile (a draft) has them: all its event types, workloads and trust domains as subjects. Stands on its own, see [Workload identity events](#workload-identity-events). |

```
 browser ── login (OpenID Connect) ──▶ example-oauth2-client ◀── SETs, pushed (RFC 8935) ──┐
    │                                        │                                             │
    │                                        └── client credentials, creates its stream ──▶│
    └── logout, password change ─────────────────────────────────▶ example-authorization-server
```

## Just a transmitter

`example-transmitter` shows what the starter makes of an application that has nothing else. Its
[`application.yaml`](example-transmitter/src/main/resources/application.yaml) names an issuer, the
events it supports and one receiver under `easyssf.transmitter`. Its one class,
[`EventController`](example-transmitter/src/main/java/org/easyssf/examples/transmitter/EventController.java),
stands for whatever part of an application knows that something happened to a user and calls
`SsfTransmitter.publish`. The application has a `JdbcTemplate`, so streams and SETs that were not
delivered are kept in its database, an H2 file under `target`. It also has the actuator, so the
transmitter has a health indicator and metrics.

```sh
cd easyssf && ./mvnw -q -o -pl easyssf-transmitter-spring-boot-examples/example-transmitter -am install -DskipTests
java -jar easyssf-transmitter-spring-boot-examples/example-transmitter/target/example-transmitter-*.jar
```

A receiver finds the transmitter, creates a stream it will poll, and fetches what happens:

```sh
T=http://localhost:9003
curl -s $T/.well-known/ssf-configuration | jq '{issuer, configuration_endpoint, delivery_methods_supported}'

# the receiver "demo" of the configuration, with its token
STREAM=$(curl -s -X POST $T/streams -H 'Authorization: Bearer demo-token' -H 'Content-Type: application/json' \
  -d '{"delivery":{"method":"urn:ietf:rfc:8936"},"events_requested":["https://schemas.openid.net/secevent/caep/event-type/session-revoked"]}')
POLL=$(echo "$STREAM" | jq -r .delivery.endpoint_url)

# something happens to a user
curl -s -X POST $T/users/alice/revoke-sessions | jq

# the receiver fetches the SET and looks into it
SETS=$(curl -s -X POST "$POLL" -H 'Authorization: Bearer demo-token' -H 'Content-Type: application/json' -d '{}')
echo "$SETS" | jq -r '.sets[]' | cut -d. -f2 | jq -R 'gsub("-";"+") | gsub("_";"/") | @base64d | fromjson'

# and acknowledges it
JTI=$(echo "$SETS" | jq -r '.sets | keys[0]')
curl -s -X POST "$POLL" -H 'Authorization: Bearer demo-token' -H 'Content-Type: application/json' \
  -d "{\"ack\":[\"$JTI\"]}" | jq
```

What the application says about its transmitter:

```sh
curl -s $T/actuator/health | jq .components.easyssfTransmitter
curl -s "$T/actuator/metrics/easyssf.transmitter.events" | jq '.measurements, .availableTags'
curl -s "$T/actuator/metrics/easyssf.transmitter.outbox.entries?tag=delivery:poll&tag=status:delivered" | jq .measurements
```

Stop the application and start it again: the stream is still there
(`curl -s $T/streams -H 'Authorization: Bearer demo-token' | jq`), and so is a SET that was not
fetched yet. For a stream that is pushed to, give `delivery` the method `urn:ietf:rfc:8935` and an
`endpoint_url`. A transmitter pushes over https only. This example lets it push to any `http` URL
(`insecure-push-endpoint-urls: http://*`), which is for trying things out. A push that failed is
tried again after 2 s, 10 s and a minute, as configured under `outbox.*`.

## Authorization server and client

In the root of the repository:

```sh
./mvnw install -DskipTests
./mvnw -pl easyssf-transmitter-spring-boot-examples/example-authorization-server spring-boot:run
./mvnw -pl easyssf-transmitter-spring-boot-examples/example-oauth2-client spring-boot:run   # second terminal
```

Start the authorization server first: the client reads its OpenID Connect metadata and registers
its stream when it starts (`Created SSF stream …`). The authorization server keeps everything in
memory, so restart the client after you restarted the authorization server.

1. Open <http://localhost:9001> and log in as `alice` / `alice` (or `bob` / `bob`). The page shows
   the session of the authorization server (`sid`) and checks every few seconds whether its own
   session still exists.
2. Open the account page of the authorization server, <http://localhost:9000>, in another tab.
3. **Log out** there. The authorization server sends a `session-revoked` event for that `sid`;
   the client ends the session it started with it and the first tab goes back to the login.

   ```
   authorization server  Publishing …/caep/event-type/session-revoked for … session={format=opaque, id=gYxs…}: 1 stream(s)
   client                Received SET 4faf5026-… (PUSH) with events [CaepSessionRevoked]
   client                CaepSessionRevoked: terminated 1 session(s) of session gYxs…
   ```
4. Log in again and **change the password** on the account page. The authorization server sends
   a `credential-change` event for the user; the client ends all sessions of that user, while
   the session at the authorization server stays.

   ```
   client                CaepCredentialChange: terminated 1 session(s) of user alice
   ```

Logging out at the client logs out at the authorization server as well (OpenID Connect
RP-Initiated Logout). The authorization server again sends `session-revoked`, for every other
client of that session.

## Receiver and transmitter in one

`example-relay` is an application between an identity provider and the services it calls. Towards
the identity provider it behaves like `example-oauth2-client`: it logs users in, has a stream there
and ends its sessions when it is told. Towards its services it is a transmitter with an issuer of
its own, and they are its receivers:

```
 authorization server ── SETs, pushed ──▶ example-relay ── SETs, pushed or polled ──▶ resource servers
   (or Keycloak)            iss: :9000      receiver and transmitter     iss: :9004
```

This suits services that the identity provider does not know as clients or cannot reach, or for
which it is not to be asked for a stream each. The application has the one stream at the identity
provider and decides what the services behind it hear. Both starters are on the class path, and
each has its half of [`application.yaml`](example-relay/src/main/resources/application.yaml):
`easyssf.receiver` for upstream, `easyssf.transmitter` for downstream. The only class with SSF code
is [`EventRelay`](example-relay/src/main/java/org/easyssf/examples/relay/EventRelay.java), an
`SsfEventHandler` that publishes every event of a verified SET again:

```java
this.transmitter.publish(eventType, eventContext.subjectFor(eventType), eventContext.eventFor(eventType),
        eventContext.idempotencyKey());
```

A service gets a new SET. The application issues and signs it and gives it a `jti` of its own, and
it is about the subject the identity provider named. That subject is the `iss` and `sub` of the
access tokens the application calls its services with, so the services know whom the SET is about.
An application whose services know users in another way maps the subject in the handler or with an
`SsfSubjectMapper`.

```sh
./mvnw -pl easyssf-transmitter-spring-boot-examples/example-authorization-server spring-boot:run
./mvnw -pl easyssf-transmitter-spring-boot-examples/example-relay spring-boot:run   # second terminal
```

Here `curl` plays a service behind the application. It creates a stream at the application and
polls it:

```sh
R=http://localhost:9004
STREAM=$(curl -s -X POST $R/streams -H 'Authorization: Bearer example-resource-server-token' -H 'Content-Type: application/json' \
  -d '{"delivery":{"method":"urn:ietf:rfc:8936"},"events_requested":["https://schemas.openid.net/secevent/caep/event-type/session-revoked"]}')
POLL=$(echo "$STREAM" | jq -r .delivery.endpoint_url)
```

Open <http://localhost:9004>, log in as `alice` / `alice`, and log out on the account page of the
authorization server, <http://localhost:9000>. The application ends its session and passes the
event on:

```
relay   Received SET 399bd12a-… (PUSH) with events [CaepSessionRevoked]
relay   CaepSessionRevoked: terminated 1 session(s) of session gYxs…
relay   CaepSessionRevoked of SET 399bd12a-… passed on as 1 SET(s) [92a09507-…]
```

```sh
curl -s -X POST "$POLL" -H 'Authorization: Bearer example-resource-server-token' -H 'Content-Type: application/json' -d '{}' \
  | jq -r '.sets[]' | cut -d. -f2 | jq -R 'gsub("-";"+") | gsub("_";"/") | (. + "==="[0:((4 - (length % 4)) % 4)]) | @base64d | fromjson'
```

The SET has `"iss": "http://localhost:9004"` and the `sub_id` of the authorization server. A
service that is a Spring Boot application is a receiver with
[`easyssf-receiver-spring-boot-starter`](../easyssf-receiver-spring-boot-starter) and
`easyssf.receiver.transmitter-issuer: http://localhost:9004`, like the resource server of
[the receiver examples](../easyssf-receiver-spring-boot-examples).

**Behind Keycloak.** The profile `keycloak` puts the application behind the Keycloak of
[the receiver examples](../easyssf-receiver-spring-boot-examples) (`docker compose up` in its
`keycloak` folder). There it takes the place of `example-oidc-client`: it runs as that client and on
its port 8082, so that the realm needs no change. Do not run the two at the same time.

```sh
./mvnw -pl easyssf-transmitter-spring-boot-examples/example-relay spring-boot:run -Dspring-boot.run.profiles=keycloak
```

Then `R=http://localhost:8082`, log in as `tester` / `test`, and end the session in Keycloak.

What to know before copying it:

- **A SET that is delivered twice is passed on once.** A handler is called again when another
  handler failed for the SET. The relay publishes under the idempotency key of the SET it
  received, so the transmitter makes the same SET of it both times, with the same `jti`, and a
  service gets it once.
- **The event is passed on when the SET is handled, and kept in memory.** The example has no
  database: with one, and both starters on it, the outbox of the transmitter survives a restart.
- **Trust moves.** A service believes the application, not the identity provider: the application
  can say anything about anybody. That is the point of putting it there, and the reason to give
  each service a token of its own.

## The authorization server

What makes it a transmitter is configuration:

```yaml
easyssf:
  transmitter:
    issuer: ${spring.security.oauth2.authorizationserver.issuer}
    events-supported: CaepSessionRevoked, CaepCredentialChange
    authorization-schemes: urn:ietf:rfc:6749
    receivers:
      example-oauth2-client:               # a client of the authorization server, by its identifier
        events: CaepSessionRevoked, CaepCredentialChange
      example-audit-client:
        events: CaepCredentialChange       # told about passwords, not about sessions
        delivery-methods: poll
        audience: https://audit.example
    authorization-server:
      configured-clients-only: true        # a client that is not named above is no receiver
```

The starter sees the authorization server and does the rest:

- **One issuer and one key.** The transmitter metadata is at
  `/.well-known/ssf-configuration` next to `/.well-known/openid-configuration`, and SETs are
  signed with the key of the ID tokens. `/jwks` and `/oauth2/jwks` publish the same key.
- **The receivers are the clients that are named.** `example-audit-client` is a second client
  without users, a service that only wants to know about password changes. Whatever it asks for,
  its stream can deliver only that one event, and only by poll.
- **A receiver calls with a token of its own.** A client gets an access token with the client credentials
  grant and manages its stream with it. `ssf.manage` allows everything; `ssf.read` allows only
  reading the configuration and the status of its streams, and polling. A token with neither scope is
  answered with 403, and a token a user got for the client is refused whatever its scopes. The
  receiver is named by its client identifier, which is also the `aud` of its SETs.
- **The endpoints are let through** by a security filter chain of their own; the filter chains
  of the authorization server do not know them.

The remaining job of the application is to say when something happened, in
[`SecurityEvents`](example-authorization-server/src/main/java/org/easyssf/examples/authorizationserver/SecurityEvents.java):

```java
@EventListener
void sessionEnded(HttpSessionDestroyedEvent event) {
    // ...
    this.transmitter.publish(
            SsfCaepEvent.builder(SsfEventTypes.CAEP_SESSION_REVOKED)
                .eventTimestamp(Instant.now())
                .reasonAdmin("en", "The session at the authorization server ended")
                .build(),
            SsfSubject.complex(
                    SsfSubjectIdentifiers.issSub(this.transmitter.getIssuer(), username),
                    SsfSubjectIdentifiers.opaque(sid(event.getId()))));
}
```

The subjects are named as the ID tokens name them, the user by `iss` and `sub` and the session by
`sid`, so a client finds its session without a mapping. The authorization server computes `sid` as
the SHA-256 hash of the session identifier; `SecurityEvents.sid` does the same.

`curl` shows the transmitter without the client:

```sh
curl -s localhost:9000/.well-known/ssf-configuration | jq .

TOKEN=$(curl -s -u example-oauth2-client:example-oauth2-client-secret localhost:9000/oauth2/token \
    -d grant_type=client_credentials -d scope=ssf.manage | jq -r .access_token)
curl -s localhost:9000/streams -H "Authorization: Bearer $TOKEN" | jq .

# a token to read with sees the streams and creates none
READ=$(curl -s -u example-oauth2-client:example-oauth2-client-secret localhost:9000/oauth2/token \
    -d grant_type=client_credentials -d scope=ssf.read | jq -r .access_token)
curl -s -o /dev/null -w '%{http_code}\n' localhost:9000/streams -H "Authorization: Bearer $READ"            # 200
curl -s -o /dev/null -w '%{http_code}\n' -X POST localhost:9000/streams -H "Authorization: Bearer $READ" \
    -H 'Content-Type: application/json' -d '{"delivery":{"method":"urn:ietf:rfc:8936"}}'                    # 403
```

### The client registration

The authorization server has one client, registered as a confidential OpenID Connect relying
party would be
([`application.yaml`](example-authorization-server/src/main/resources/application.yaml)):

- the secret is stored as a bcrypt hash, and the client authenticates with `client_secret_basic`;
- `authorization_code` with **PKCE required** and `refresh_token` for the login of users,
  `client_credentials` for the stream;
- one exact redirect URI and one post-logout redirect URI;
- the scopes `openid` and `profile` for the login, with the claims of `profile` in the ID token
  ([`IdTokenConfiguration`](example-authorization-server/src/main/java/org/easyssf/examples/authorizationserver/IdTokenConfiguration.java)),
  and `ssf.read` and `ssf.manage` for the client itself;
- access tokens live five minutes, refresh tokens are not reused.

The same client logs users in and is the receiver, on purpose: the events are about the sessions
this client has, and the SETs are addressed to its client identifier. The price is that a login
could ask for `ssf.manage` as well. The transmitter refuses such a token, because it is the user's
and not the client's.

## The client

It contains no SSF code. `spring.security.oauth2.client.*` logs users in, with the registration
spelled out (authentication method, grant type, redirect URI, the scopes `openid` and `profile`)
and everything about the provider read from its OpenID Connect metadata.
`easyssf.receiver.*` names the authorization server as the transmitter, lets the application
create a PUSH stream with a token of the same client, and says which events end sessions. See
[`application.yaml`](example-oauth2-client/src/main/resources/application.yaml).

## Several tenants

`example-multi-tenant-transmitter` is one application whose tenants are each a transmitter: an
issuer below a path of its own, a signing key of its own, receivers of its own. The tenants are
neither beans nor configuration. They are kept in the
[`TenantDirectory`](example-multi-tenant-transmitter/src/main/java/org/easyssf/examples/multitenant/TenantDirectory.java),
which implements the two interfaces the starter asks with the issuer of a request:

- `SsfTransmitterResolver`: which transmitter is that? A tenant is served from the moment it is
  in the directory, and no longer when it is gone. No route and no security rule is added for it.
- `SsfReceiverAuthenticator`: which receiver **of that tenant** is calling? The token of a
  receiver of one tenant is no token at another.

The transmitters share the stores, the outbox and the pusher the starter provides; each of these
is asked with the issuer, so the tenants do not meet in them.

```sh
./mvnw -pl easyssf-transmitter-spring-boot-examples/example-multi-tenant-transmitter spring-boot:run
```

It starts with the tenants `acme` and `globex`, whose receivers have the tokens `acme-token` and
`globex-token`.

```sh
B=localhost:9002

# every tenant is a transmitter of its own
curl -s $B/.well-known/ssf-configuration/tenants/acme | jq '{issuer, jwks_uri, configuration_endpoint}'
curl -s $B/.well-known/ssf-configuration/tenants/globex | jq .issuer

# the receiver of acme creates its stream; at globex its token is refused
STREAM=$(curl -s $B/tenants/acme/streams -H 'Authorization: Bearer acme-token' \
    -H 'Content-Type: application/json' -d '{"delivery":{"method":"urn:ietf:rfc:8936"}}' | jq -r .stream_id)
curl -s -o /dev/null -w '%{http_code}\n' $B/tenants/globex/streams -H 'Authorization: Bearer acme-token'   # 401

# something happens to a user of acme: the receivers of acme learn of it, signed with the key of acme
curl -s -X POST $B/admin/tenants/acme/users/alice/revoke-sessions | jq .
curl -s $B/tenants/acme/poll/$STREAM -H 'Authorization: Bearer acme-token' \
    -H 'Content-Type: application/json' -d '{}' \
    | jq '.sets[] | split(".")[1] | gsub("-";"+") | gsub("_";"/") | @base64d | fromjson'

# a tenant is added while the application runs, and is a transmitter at once
curl -s -X POST $B/admin/tenants/initech | jq .          # shows the token of its receiver, once
curl -s $B/.well-known/ssf-configuration/tenants/initech | jq .issuer

# and removed: its streams go with it, its endpoints are gone
curl -s -X DELETE $B/admin/tenants/initech
curl -s -o /dev/null -w '%{http_code}\n' $B/.well-known/ssf-configuration/tenants/initech           # 404
```

`/admin/tenants` is open to everybody and the first two tokens can be guessed, because this is a
demo. An application would keep the tenants in a database, look them up there in `resolve` (and
cache them, it is called for every request), and authenticate the receivers of a tenant with what
that tenant has for them, OAuth 2.0 clients for example.

## Workload identity events

`example-wise-transmitter` is the transmitter of a trust domain authority. It tells its relying
parties what happens to the workloads of the trust domain `trust.example.com` with the events of
the [Workload Identity Shared Events profile](https://github.com/openid/ssf-wise-profile)
(OpenID WISE). The profile is a **draft**: easyssf has no constants for its event types, as their
names and their namespace may still change, and this example shows that none are needed. What is
specific to the profile is in three places, and these are what changes when the draft does:

- [`application.yaml`](example-wise-transmitter/src/main/resources/application.yaml) names the
  family with its namespace and its 26 event types (`easyssf.event-families.wise`), each by what
  follows the namespace, and the transmitter supports the family (`events-supported: wise`).
  Every event type gets an alias from that, such as `WiseWorkloadDisabled`.
- [`WiseEventType`](example-wise-transmitter/src/main/java/org/easyssf/examples/wise/WiseEventType.java)
  says of each event type whether it is about a workload or about a trust domain, and which
  members its payload has to have.
- [`WorkloadEvents`](example-wise-transmitter/src/main/java/org/easyssf/examples/wise/WorkloadEvents.java)
  publishes them, built member by member with `SsfGenericEvent.builder`.

How the transmitter is set up for what the profile asks of one:

| The profile | In the example |
|---|---|
| The subject is a top-level `sub_id` in the `uri` format: a workload by its Workload Identifier, `wimse://trust.example.com/workload/payment-service` (`spiffe://...` for SPIFFE) | `SsfSubject.uri(...)` |
| An event about a trust domain as a whole has its origin as the subject, `wimse://trust.example.com` | the same, without a path; for the events about a federation it is the trust domain of the partner |
| Events of one occurrence share a `txn` | `SsfPublication.builder(...).transactionId(txn)`: a workload that is disabled and its credential that is revoked with it |
| Every event has an `event_timestamp`, in seconds | `SsfGenericEvent.builder(...).eventTimestamp(Instant.now())` |
| A transmitter verifies that a receiver may have the events of a subject | `default-subjects: none`: a stream gets the events of the subjects its receiver added, and nothing before |
| | `match-subjects-by-origin: true`: a receiver that added the trust domain follows every workload under it |

```sh
cd easyssf && ./mvnw -q -o -pl easyssf-transmitter-spring-boot-examples/example-wise-transmitter -am install -DskipTests
java -jar easyssf-transmitter-spring-boot-examples/example-wise-transmitter/target/example-wise-transmitter-*.jar
```

A relying party creates a stream, follows the trust domain, and fetches what happens:

```sh
T=http://localhost:9005
AUTH='Authorization: Bearer demo-token'

# without events_requested the stream asks for every event type of the profile
STREAM=$(curl -s -X POST $T/streams -H "$AUTH" -H 'Content-Type: application/json' \
  -d '{"delivery":{"method":"urn:ietf:rfc:8936"}}')
ID=$(echo "$STREAM" | jq -r .stream_id); POLL=$(echo "$STREAM" | jq -r .delivery.endpoint_url)

# nothing yet: the relying party follows no subject
curl -s -X POST "$T/workloads/payment-service/disable?reason=compromise" | jq .sets

# it follows the trust domain, and with it every workload of the trust domain
curl -s -X POST $T/subjects/add -H "$AUTH" -H 'Content-Type: application/json' \
  -d "{\"stream_id\":\"$ID\",\"subject\":{\"format\":\"uri\",\"uri\":\"wimse://trust.example.com\"}}"

# a workload is disabled and its credential revoked with it: two SETs with one txn
curl -s -X POST "$T/workloads/payment-service/disable?reason=compromise" | jq

# any other event of the profile, by its name; one about the trust domain needs no workload
curl -s -X POST "$T/events/workload-degraded?workload=payment-service" -H 'Content-Type: application/json' \
  -d '{"trust_level":"restricted","previous_trust_level":"full","reason":"anomaly_detected"}' | jq
curl -s -X POST $T/events/trust-anchor-rotated -H 'Content-Type: application/json' \
  -d '{"anchor_type":"jwks","trust_domain":"trust.example.com","new_key_id":"kid:signing-2025-q1"}' | jq

# the relying party fetches the SETs and looks into them
curl -s -X POST "$POLL" -H "$AUTH" -H 'Content-Type: application/json' -d '{}' \
  | jq -r '.sets[]' | cut -d. -f2 | jq -R 'gsub("-";"+") | gsub("_";"/") | @base64d | fromjson | {txn, sub_id, events}'
```

[`example-wise-transmitter.http`](example-wise-transmitter/example-wise-transmitter.http) has a
request for each of the 26 event types, with the payloads of the examples in the profile, for the
HTTP client of IntelliJ IDEA.

A receiver with `easyssf-receiver-spring-boot-starter` names the family the same way and sets a
maximum age for its events, because the profile has a receiver refuse events that are unreasonably
old:

```yaml
easyssf:
  event-families:
    wise:
      namespace: https://schemas.openid.net/secevent/wise/event-type/
      event-types: workload-disabled, credential-revoked
  receiver:
    stream:
      events-requested: wise
    set-validation:
      event-max-age:
        wise: 5m
```

Its handlers get the events as `SsfGenericEvent`, by their type and with their payload as a map.

What the example leaves out: it has one receiver with a token and delivers any subject that
receiver adds. An authority decides which relying party may follow which workload, with a
receiver registration for each and an `SsfStreamEventFilter`, see
[the transmitter](../easyssf-transmitter/README.md).

## Without TLS

All applications use `http://localhost`. SSF requires https; easyssf makes the one exception a
developer needs: a transmitter whose issuer is an `http` URL of a loopback address, and a receiver
that accepts such a transmitter. A transmitter still pushes over https only, so the examples name
the `http` URLs they push to with `easyssf.transmitter.insecure-push-endpoint-urls`. The
authorization server names the push endpoints of its two clients. For anything but `localhost` all
of this needs https.

Both run on `localhost`, where cookies do not tell ports apart. Each application therefore names
its session cookie (`server.servlet.session.cookie.name`); otherwise one login would end the other.
