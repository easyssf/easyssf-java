# easyssf-transmitter-spring-boot-starter

Makes a Spring Boot application an SSF transmitter. Like
[`easyssf-transmitter`](../easyssf-transmitter), which it configures, it is a proof of concept and
**not published**: build the project and use the snapshot from your local repository.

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
    issuer: https://idp.example                 # required
    events-supported: [CaepSessionRevoked, CaepCredentialChange]
    signing:
      jwk-location: file:/etc/idp/ssf-signing-key.json
    receivers:
      acme:
        access-token: ${ACME_SSF_TOKEN}
        audience: https://acme.example
```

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
stream with its token and gets the events, polled or pushed. What a transmitter does and leaves
out is described in the [README of `easyssf-transmitter`](../easyssf-transmitter/README.md).

## Endpoints

In a Spring MVC application the endpoints of the transmitter are served below its issuer, and its
metadata at `/.well-known/ssf-configuration` before the path of the issuer (SSF 1.0, section 7.2).
No path is configured: a request is one for the transmitter when its URL names one of its
endpoints, and every other request is left to the application. With the issuer
`https://idp.example/tenants/acme`, `/tenants/acme/status` is the stream status endpoint and
`/status` is the application's.

- **The URL has to be the one the receiver called.** Behind a reverse proxy set
  `server.forward-headers-strategy`, or the host the application sees is not the one of the
  issuer and every request is answered by the application, with 404.
- **A servlet context path** is part of the issuer path. The metadata is then expected at
  `/.well-known/ssf-configuration/<context path>`, outside the application: the proxy has to
  route it, to `/<context path>/.well-known/ssf-configuration` it cannot be, as the endpoints read
  the issuer off the URL.
- **With Spring Security** a filter chain of its own lets these requests through, without session
  and CSRF protection; the rest of the application keeps its security. The endpoints authenticate
  the receiver themselves, metadata and JWK Set are public.
- **A page of another origin** may read the metadata and the JWK Set, which are public documents:
  OpenID Connect Discovery recommends that, and so does the draft of SSF 1.1 (section 7.2), so
  that a client in a browser can find a transmitter and verify a SET.
  `easyssf.transmitter.endpoints.cors.enabled: false` turns it off. Stream management and poll
  delivery need a token and permit no request of another origin, as the draft says. The
  endpoints have a handler mapping of their own, so the CORS configuration of the
  application (`addCorsMappings`, a `CorsConfigurationSource`) does not apply to them. Its MVC
  interceptors do: the ones a `WebMvcConfigurer` registers and `MappedInterceptor` beans see the
  requests of receivers like every other request, as the same objects, so one that keeps state
  keeps it once.

## Configuration

| Property | Default | |
|---|---|---|
| `easyssf.transmitter.enabled` | `true` | Whether the transmitter is enabled. |
| `easyssf.transmitter.issuer` | | The issuer, an https URL without query and fragment; `http` for a loopback address, see [Development without TLS](#development-without-tls). Without it there is no transmitter of the properties. |
| `easyssf.transmitter.events-supported` | every CAEP, RISC and SCIM event type easyssf knows | The event types the transmitter can deliver, as URIs or aliases, or the name of a family for all its event types (`caep`, or one of `easyssf.event-families`). An event type of the application is offered when it is named here, by its URI or by an alias registered with `SsfEventTypes.registerAlias`. |
| `easyssf.transmitter.delivery-methods` | `push`, `poll` | The delivery methods a receiver may ask for. |
| `easyssf.transmitter.default-subjects` | `all` | `all`: a stream gets the events of all subjects but the ones its receiver removes. `none`: only of the ones it adds (SSF 1.0, section 7.1). |
| `easyssf.transmitter.subject-management-enabled` | `true` | Whether receivers add subjects to their streams and remove them. `false`: the transmitter has no Add Subject and no Remove Subject Endpoint (404) and its metadata names none, which SSF 1.0, section 7.1 allows; With `default-subjects` `none` a stream then gets the events of the subjects the application registers for it itself only, which a warning says at the start. Subjects that were registered before stay in effect. |
| `easyssf.transmitter.match-subjects-by-origin` | `false` | Whether a `uri` subject without a path that a receiver added or removed stands for every `uri` subject under it: with `wimse://trust.example.com` a stream gets, or no longer gets, the events about `wimse://trust.example.com/workload/payment`. For transmitters whose subjects are workload identifiers in trust domains; not part of the subject matching of SSF 1.0, section 8.1.3.1. Rules of the application are `SsfSubjectMatcher` beans, which add to it, see [the limits of the transmitter](../easyssf-transmitter/README.md). |
| `easyssf.transmitter.authorization-schemes` | `urn:ietf:rfc:6750` | The `spec_urn` values published in the metadata (SSF 1.0, section 7.1.1). |
| `easyssf.transmitter.max-poll-events` | `100` | The most SETs one poll response carries. |
| `easyssf.transmitter.max-set-size` | `65535B` | How large a signed SET may be. An event that makes a larger one is refused when it is published (`IllegalArgumentException`). The default, 64 KB less a byte, is what the outbox holds on MySQL and MariaDB; a larger value needs `PAYLOAD` to be `MEDIUMTEXT` there, and receivers that take it (the receiver of this library takes 256 KB in a push). |
| `easyssf.transmitter.profiles` | `ssf-1-0` | The versions of the protocol the transmitter speaks; with `sse-caep` also the legacy one, see [the legacy profile](../easyssf-transmitter/README.md#the-legacy-profile-sse). |
| `easyssf.transmitter.receivers.<name>.access-token` | | The bearer token of the receiver (RFC 6750). Without it the receiver is a client of the authorization server the application is. |
| `easyssf.transmitter.receivers.<name>.client-id` | the name | The OAuth 2.0 client that is this receiver. |
| `easyssf.transmitter.receivers.<name>.issuer-uri` | | For a client of another authorization server: its issuer, the `iss` of the access tokens. |
| `easyssf.transmitter.receivers.<name>.jwk-set-uri` | from the metadata of the issuer | Where the keys of that authorization server are. |
| `easyssf.transmitter.receivers.<name>.introspection.uri` | | The introspection endpoint (RFC 7662) of that authorization server. With it its access tokens are asked about rather than verified as JWTs, for all receivers of that issuer: opaque tokens work and a revoked one is refused. `https`, or `http` on this machine. |
| `easyssf.transmitter.receivers.<name>.introspection.client-id` | | The client the transmitter is at that authorization server, to call the introspection endpoint with `client_secret_basic`. |
| `easyssf.transmitter.receivers.<name>.introspection.client-secret` | | The secret of that client. |
| `easyssf.transmitter.receivers.<name>.introspection.client-registration` | | A Spring Security client registration in place of `client-id` and `client-secret`: the endpoint is called as that client, with its `client-authentication-method`, and is read from the metadata of its provider unless `uri` is set. |
| `easyssf.transmitter.receivers.<name>.introspection.client-assertion-audience` | the `issuer-uri` | Who the assertion of a client registration with `client_secret_jwt` is for, its `aud`. An authorization server that expects the URL of its token endpoint or of its introspection endpoint there gets that URL here. |
| `easyssf.transmitter.receivers.<name>.client-registration` | | A Spring Security client registration that stands for `issuer-uri`, `jwk-set-uri` and `client-id`. |
| `easyssf.transmitter.receivers.<name>.events` | all supported | The event types the receiver may get, named as in `events-supported`. |
| `easyssf.transmitter.receivers.<name>.delivery-methods` | all offered | The delivery methods the receiver may ask for. |
| `easyssf.transmitter.receivers.<name>.push-endpoint-urls` | any https URL | Where the transmitter may push its SETs: exact URLs, or URLs with `*` at the end, e.g. `https://receiver.example/ssf/*`. |
| `easyssf.transmitter.receivers.<name>.audience` | the name | The `aud` of the SETs for the receiver. |
| `easyssf.transmitter.receivers.<name>.access` | `manage` | The most the receiver may do: `manage` everything, or `read`, see [What a receiver may do](#what-a-receiver-may-do). |
| `easyssf.transmitter.receivers.<name>.profile` | `ssf-1-0` | The version of the protocol the receiver speaks. |
| `easyssf.transmitter.receivers.<name>.min-verification-interval` | the one of the transmitter | How long this receiver has to wait between two verification requests. `0` for no limit. |
| `easyssf.transmitter.receivers.<name>.inactivity-timeout` | the one of the transmitter | How long this receiver may stay away from its stream; `0` for as long as it likes. What becomes of the stream then is `easyssf.transmitter.inactivity-action`, for all receivers. |
| `easyssf.transmitter.receivers.<name>.default-stream-status` | `enabled` | The status a stream of this receiver has when it was created: `enabled`, `paused` (what is published meanwhile is kept for it) or `disabled` (it is not). A stream that is not created enabled is enabled through the stream administration, or by its receiver. |
| `easyssf.transmitter.receivers.<name>.verify-stream-after-creation` | the one of the transmitter | Whether a stream of this receiver gets a verification event when it was created. |
| `easyssf.transmitter.receivers.<name>.verification-regardless-of-status` | `false` | Whether a stream of this receiver gets a verification event also while it is paused or disabled, as Keycloak sends them; something the two sides agree on before the receiver creates its stream. By default the transmitter keeps to SSF 1.0, section 8.1.2, as the conformance suite reads it: a paused stream gets the verification event when it is enabled, a disabled one gets none. |
| `easyssf.transmitter.receivers.<name>.trace-propagation` | `false` | Whether the pushes to this receiver carry the trace context of the transmitter (`traceparent`), so that the receiver continues the trace of the event. It tells the receiver the trace identifiers of the transmitter. See [Tracing](../easyssf-transmitter/README.md#tracing). |
| `easyssf.transmitter.insecure-push-endpoint-urls` | none | Patterns of the `http` URLs the transmitter pushes SETs to; without them it pushes over https only. For development: `http://localhost:9001/ssf/*`, or `http://*` for any. See [Development without TLS](#development-without-tls). |
| `easyssf.transmitter.public-push-endpoints-only` | `false` | Whether the transmitter pushes to public addresses only: a push endpoint whose host is, or leads to, a loopback, private or link-local address is refused, when a stream is created and before every push. Adds to an `SsfPushEndpointPolicy` bean of the application. See [Where the transmitter pushes](../easyssf-transmitter/README.md#where-the-transmitter-pushes). |
| `easyssf.transmitter.min-verification-interval` | `60s` | How long a receiver has to wait between two verification requests for a stream; a request that comes sooner is answered with 429. `0` for no limit. |
| `easyssf.transmitter.verify-stream-after-creation` | `false` | Whether a stream gets a verification event when it was created, without its receiver asking and so without a `state` (SSF 1.0, section 8.1.4). Some receivers wait for that event and never ask for one, Apple Business Manager among them. Not counted for `min-verification-interval`. |
| `easyssf.transmitter.verify-stream-after-creation-delay` | `1500ms` | How long that verification event waits before it is pushed, so that it does not arrive before the receiver has the answer that tells it its stream. `0` to push it at once. |
| `easyssf.transmitter.stream-per-delivery-method` | `false` | Whether a receiver may have a stream that is pushed to and a stream it polls, with different event types, rather than one stream. |
| `easyssf.transmitter.inactivity-timeout` | | How long a receiver may stay away from its stream: no poll and no call to the stream management API. Published as `inactivity_timeout` (SSF 1.0, section 8.1.1). Without it streams do not expire. |
| `easyssf.transmitter.inactivity-action` | `pause` | What becomes of a stream whose receiver stayed away for that long: `pause`, `disable` or `delete`. See [Receivers that went quiet](../easyssf-transmitter/README.md#receivers-that-went-quiet). |
| `easyssf.transmitter.signing.jwk-location` | a key generated at startup | The private signing key as a JWK in a JSON file, RSA or EC. |
| `easyssf.transmitter.signing.jwk-set-location` | | Several keys as a JWK Set in a JSON file, in place of `jwk-location`: the first private key signs, all keys are published. See [Changing the signing key](#changing-the-signing-key). |
| `easyssf.transmitter.endpoints.enabled` | `true` | Whether the application serves the endpoints with Spring MVC. |
| `easyssf.transmitter.endpoints.max-request-size` | `256KB` | The largest request body the endpoints read; a larger one is answered with 413. |
| `easyssf.transmitter.endpoints.cors.enabled` | `true` | Whether the metadata and the JWK Set may be read from a page of another origin (CORS): they are answered with `Access-Control-Allow-Origin: *`, and a preflight request for them is answered. The endpoints a receiver authenticates for never permit it. |
| `easyssf.transmitter.endpoints.security.enabled` | `true` | Whether a security filter chain lets receivers through to the endpoints. |
| `easyssf.transmitter.administration.manage-authority` | | The authority of Spring Security that allows operating the transmitter: changing streams and the outbox, and looking at them (`ROLE_SSF_ADMIN`, `SCOPE_ssf.admin`). Without it nothing is checked, see [Who may operate the transmitter](#who-may-operate-the-transmitter). |
| `easyssf.transmitter.administration.read-authority` | | The authority that allows looking only. Needs `manage-authority`. |
| `easyssf.transmitter.jdbc.enabled` | `true` | Whether streams, their subjects and undelivered SETs are kept in the database if the application has a `JdbcTemplate`. Otherwise in memory. |
| `easyssf.transmitter.jdbc.initialize-schema` | `embedded` | When the tables are created and brought to the schema of the release, by the numbered migration scripts of `easyssf-transmitter-jdbc`: `embedded` for embedded databases only, `always` or `never`. With `never` the application stops if a table is missing, or if the version table of the library says the tables are behind; an installation that applies the scripts with a migration tool has no such table. See [Versions of the schema](../easyssf-transmitter-jdbc/README.md#versions-of-the-schema). |
| `easyssf.transmitter.jdbc.table-prefix` | `EASYSSF_` | The prefix of the table names. |
| `easyssf.transmitter.jdbc.database` | the one the JDBC driver names | The database to take the one of the application for, where it is compatible with another and its driver reports a name of its own: `postgresql`, `mysql`, `mariadb`, `oracle`, `sqlserver` or `h2`. The tables and statements are the ones of that database; `mariadb` also for a MariaDB server behind the driver of MySQL, which reports MySQL. |
| `easyssf.transmitter.jdbc.store-receivers` | `false` | Whether the receivers are kept in the database as well; the receivers of `receivers.*` are written there on startup. |
| `easyssf.transmitter.outbox.interval` | `5s` | How often the outbox is looked through for SETs that are due again. A SET is pushed at once when it is published. |
| `easyssf.transmitter.outbox.batch-size` | `100` | How many SETs are taken from the outbox at a time. |
| `easyssf.transmitter.outbox.max-attempts` | `9` | How often a SET is pushed before it is given up: once more than there are delays in `backoff`, so that the last one is waited as well, about 31 hours in all. |
| `easyssf.transmitter.outbox.backoff` | `1s,5s,30s,2m,10m,1h,6h,24h` | How long to wait after the first failed push of a SET, after the second, and so on. |
| `easyssf.transmitter.outbox.claim-lease` | `5m` | How long an instance may hold the SETs it took before another instance takes them. |
| `easyssf.transmitter.outbox.per-stream-batch-size` | `0` | How many SETs of one stream are taken before those of the next; 0 for the oldest SETs whatever their stream. |
| `easyssf.transmitter.outbox.delivery-concurrency` | `1` | To how many streams SETs are pushed at the same time. |
| `easyssf.transmitter.outbox.pending-max-age` | `3d` | How long a SET may wait before it is given up. |
| `easyssf.transmitter.outbox.delivered-retention` | `1h` | How long a delivered SET is kept, so that it is not queued twice. |
| `easyssf.transmitter.outbox.dead-letter-retention` | `7d` | How long a SET that was given up is kept, counted from when it was given up. |
| `easyssf.transmitter.outbox.parallel` | `false` | Whether the instances of the application deliver at the same time, each to streams of its own, rather than one after another under a lock. |
| `easyssf.transmitter.outbox.poll.pending-max-age` | `7d` | How long a SET may wait for its receiver to fetch it before it is given up. |
| `easyssf.transmitter.outbox.poll.delivered-retention` | `1h` | How long an acknowledged SET is kept. |
| `easyssf.transmitter.outbox.poll.dead-letter-retention` | `14d` | How long a fetched SET that was given up, or that the receiver reported an error for, is kept. |
| `easyssf.transmitter.outbox.poll.cleanup-interval` | `1m` | How often SETs that waited too long are given up and settled ones removed. |
| `easyssf.transmitter.metrics.enabled` | `true` | Whether the transmitter is measured with Micrometer if the application has a `MeterRegistry`. |
| `easyssf.transmitter.metrics.outbox-counts-max-age` | `10s` | For how long the gauge of the outbox answers with what it read last, so that frequent scrapes do not query the outbox every time. |
| `easyssf.transmitter.observations.enabled` | `true` | Whether the publication of an event, the SETs queued for it and their pushes are observed with Micrometer if the application has an `ObservationRegistry`, so that a tracer shows them as one trace. See [Tracing](../easyssf-transmitter/README.md#tracing). |
| `easyssf.transmitter.authorization-server.enabled` | `true` | In an application that is a Spring Authorization Server: whether its clients are receivers and its key signs the SETs. |
| `easyssf.transmitter.authorization-server.configured-clients-only` | `false` | Whether only the clients that are receivers under `receivers.*` may call the transmitter. |
| `easyssf.transmitter.oauth2.manage-scope` | `ssf.manage` | The scope of an access token that allows everything. |
| `easyssf.transmitter.oauth2.read-scope` | `ssf.read` | The scope of an access token that allows reading the configuration and status of streams, and polling. |
| `easyssf.transmitter.oauth2.client-credentials-only` | `true` | Whether only a token of the client itself is accepted, not one a user got for the client. |
| `easyssf.transmitter.oauth2.audiences` | the issuer of the transmitter | What the `aud` of an access token of another authorization server has to name one of. |
| `easyssf.transmitter.oauth2.client-id-claims` | `client_id`, `azp` | The claims the client of such a token is read from, the first that is there. |
| `easyssf.transmitter.oauth2.client-token-claims` | `sub` is `{client_id}` | How such a token shows that the client got it for itself: the value one of these claims has to have, with `{client_id}` for the client and `{client_id:lowercase}` for it in lower case. What is set takes the place of the default. |
| `easyssf.transmitter.oauth2.introspection-cache-duration` | `0` | How long the answer of an introspection endpoint for an active token is kept, at most until the token expires; `0` asks with every request. A revoked token is accepted for that long at most. |
| `easyssf.transmitter.oauth2.insecure-urls` | none | Patterns of the `http` URLs of authorization servers the transmitter calls without TLS: for their metadata, their keys (`jwk-set-uri`) and their introspection endpoint. Without them it calls https only, and http on this machine. For development: `http://keycloak:8080/*`, or `http://*` for any. |
| `easyssf.event-aliases.<alias>` | | Aliases for event type URIs of the application, usable wherever an event type is named. Not at `easyssf.transmitter.*`, as they are the same for a receiver of the application, whose starter reads the same property. |
| `easyssf.event-families.<name>` | | A family of event types of the application, or of a profile that is still a draft, by the name it is referred to with: `.namespace`, what the URIs of its event types start with, ending in `/` or `:`, and `.event-types`, its event types by what follows the namespace (`workload-disabled`), each of which gets an alias (`WiseWorkloadDisabled`). The name of the family stands for all of them in `events-supported` and in the `events` of a receiver. Shared with a receiver of the application like the aliases. |

Without `signing.jwk-location` the key is generated for the run and a warning is logged: every
start and every instance has another key, which is fine for development only.

## Delivery, the database and metrics

A SET is written into an outbox and pushed from there, at once and again after a failure, see
[Delivery](../easyssf-transmitter/README.md#delivery) for what happens to it. `outbox.*` sets how
often and for how long.

**In memory** by default: streams and SETs that were not delivered are gone with the process.

**In the database of the application** as soon as it has a `JdbcTemplate`
(`spring-boot-starter-jdbc` and a data source): streams, their subjects and the outbox are kept in
the tables of [`easyssf-transmitter-jdbc`](../easyssf-transmitter-jdbc), and all instances of the
application share them. An embedded database gets the tables on startup; for any other, run
the schema script of that module or set `jdbc.initialize-schema=always`. PostgreSQL, MySQL,
MariaDB, Oracle Database and Microsoft SQL Server have a script; the first three are tested with
the project, the other two by hand. The instances take turns at
delivering through a lock in the database.

The stores run on the `JdbcTemplate`, so they take part in the transactions of the application:

```java
@Transactional
public void disable(String userId) {
    users.disable(userId);                                   // the change
    transmitter.publish(SsfRiscEvent.builder(SsfEventTypes.RISC_ACCOUNT_DISABLED).build(), subjectOf(userId));
}                                                            // one commit for both
```

The event is queued if and only if the change is stored, and it is pushed right after the commit:
the starter gives the transmitter a hook into Spring's transactions for that
(`SsfAfterCommitExecutor`). After a rollback there is nothing to push.

A `SsfJdbcDialect` bean replaces the SQL that differs between databases, and a bean of a store
replaces that store. The receivers stay in memory unless `jdbc.store-receivers=true`: then the
`SsfReceiverRegistrationStore` bean is on the database, receivers that are registered there while
the application runs are known to all instances, and the receivers of `receivers.*` are written
to it on startup. A receiver that is taken out of the configuration stays in the table until it is
deleted there; it cannot authenticate any more, as its token was in the configuration.

**Metrics** are recorded as soon as the application has a `MeterRegistry` (the actuator):

| Meter | Counts | Tags besides `transmitter` |
|---|---|---|
| `easyssf.transmitter.events` | SETs made for a stream | `receiver`, `delivery`, `event` |
| `easyssf.transmitter.events.suppressed` | events a stream did not get | `receiver`, `reason`: `stream_disabled`, `event_not_requested`, `subject`, `filter`, `duplicate` (published before under the same idempotency key), `too_large` (the SET exceeds `max-set-size`; the publish failed) |
| `easyssf.transmitter.push` (timer) | push requests and how long receivers took | `receiver`, `outcome`: `delivered`, `refused`, `deferred`, `retry`, `orphaned`, `not_allowed` (the `SsfPushEndpointPolicy` refused the endpoint) |
| `easyssf.transmitter.dead.letters` | SETs that were given up | `receiver`, `delivery`, `cause`: `attempts_exhausted`, `handler`, `orphaned`, `pending_max_age`, `receiver_error` |
| `easyssf.transmitter.poll.requests`, `.poll.served`, `.poll.acknowledged`, `.poll.rejected` | poll requests and the SETs they fetched, acknowledged and reported an error for | `receiver` |
| `easyssf.transmitter.verifications` | verification events, and verification requests that came too soon | `receiver`, `outcome`: `sent`, `rate_limited` |
| `easyssf.transmitter.outbox.entries` (gauge) | entries of the outbox right now | `delivery`, `status`: `pending`, `held`, `delivered`, `dead_letter` |

`transmitter` is the issuer and `receiver` the name of the receiver, so the number of series grows
with the receivers. A rising `outbox.entries{status="pending"}` or any `dead.letters` is what to
put an alarm on. The gauge reads the outbox at most every `metrics.outbox-counts-max-age`.

**Health**: with the actuator there is an `easyssfTransmitter` health indicator. It says whether
the outbox can be read, which is what a transmitter cannot work without, with one cheap lookup
whose answer is kept for ten seconds. How much waits in the outbox is not health and is in the
metrics. `management.health.easyssf-transmitter.enabled=false` switches it off.

**The outbox for operators**: with the Actuator there is an endpoint `easyssfoutbox`, which nobody
reaches unless the application exposes it (`management.endpoints.web.exposure.include`):

```sh
curl -s localhost:8080/actuator/easyssfoutbox | jq          # counts by status, and the SETs that were given up
curl -s localhost:8080/actuator/easyssfoutbox/{id} | jq     # one entry
curl -s -X POST localhost:8080/actuator/easyssfoutbox/{id}  # try it again, with all its attempts
curl -s -X DELETE localhost:8080/actuator/easyssfoutbox/{id}
```

An entry is shown with its receiver, stream, `jti`, event type, attempts and the error of its last
attempt as the receiver sent it, never with the SET itself. Trying again and removing change the
outbox: expose the endpoint to operators only. `management.endpoint.easyssfoutbox.enabled=false`
takes it away. In code the same is `SsfTransmitter.outboxAdministration()`.

**Several instances**: with the outbox in the database one instance at a time delivers, in turns.
`outbox.parallel=true` lets all of them deliver at once, each to streams of its own; see
[Several nodes that deliver at the same time](../easyssf-transmitter-jdbc/README.md#several-nodes-that-deliver-at-the-same-time).

## Administering streams

A receiver manages its stream through the endpoints. The application manages the streams of all
receivers through `SsfTransmitter.streamAdministrationService()`: look at them, pause, disable and
enable one, delete one, send a verification event. A status the application changes is told to
the receiver with a stream updated event (SSF 1.0, section 8.1.5), also to a stream that was just
paused or disabled. The receiver may change that status again, as the specification lets it.
Pausing a stream:

```java
transmitter.streamAdministrationService()
    .updateStatus(streamId, SsfStreamStatus.PAUSED, "maintenance until 14:00 UTC");
```

## Who may operate the transmitter

`streamAdministrationService()`, `outboxAdministration()` and the Actuator endpoint `easyssfoutbox`
ask an `SsfTransmitterAuthorizer` before they do or return anything. Without one everything is
allowed to whoever reaches the beans, which is the default. With Spring Security two properties
name who may:

```yaml
easyssf:
  transmitter:
    administration:
      manage-authority: ROLE_SSF_ADMIN     # change streams and the outbox, and look
      read-authority: ROLE_SSF_VIEWER      # look only; optional
```

The caller is the one of the security context. One that is not authenticated gets an
`AuthenticationCredentialsNotFoundException` and one without the authority an
`AccessDeniedException`, so a request is answered with 401 or 403 as for every other check of the
application. Code that runs without a user, a `@Scheduled` job, wraps what it calls:

```java
SsfTransmitterAuthorizer.asSystem(() -> transmitter.streamAdministrationService().expireInactiveStreams());
```

To decide by more than two authorities, by the tenant or the receiver for instance, declare an
`SsfTransmitterAuthorizer` bean; it takes the place of the properties and is asked with the
operation (`stream:delete`) and the issuer, receiver and stream it is about. The endpoints of the
receivers and `publish` are not asked, nor are the health indicator and the metrics.

## Changing the signing key

A SET is signed when it is queued and may be delivered days later, and a receiver finds its key by
`kid` in the JWK Set. A key that no longer signs therefore stays published until the SETs signed
with it are delivered or given up (`outbox.pending-max-age`, three days). With
`signing.jwk-set-location` all instances get the same keys from one file, and the key is changed
in three deployments:

1. Add the new key to the set, after the current one: it is published and does not sign yet, so
   receivers that keep the JWK Set for a while have it in time. Only its public part is needed.
2. Put the new key first, with its private part: it signs. Leave the key before in the set; its
   public part is enough.
3. When the SETs of the key before are gone, take it out.

An application that holds its key elsewhere declares a `SsfSetSigner` bean; `NimbusSsfSetSigner`
has `rotate` and `retire` for changing the key of one instance while it runs. With Spring
Authorization Server the key of the authorization server signs, and changing it is its business.

## With Spring Authorization Server

An application that is a [Spring Authorization Server](https://docs.spring.io/spring-authorization-server/reference/overview.html)
is a transmitter with its issuer alone:

```yaml
easyssf:
  transmitter:
    issuer: ${spring.security.oauth2.authorizationserver.issuer}
    authorization-schemes: urn:ietf:rfc:6749
```

- **Its clients are the receivers.** A receiver calls the transmitter with an access token the
  authorization server issued to it. A client becomes a receiver with settings of its own by
  being named under `receivers.*`, without an access token:

  ```yaml
  easyssf:
    transmitter:
      receivers:
        acme-client:                      # the identifier of the client, or any name with 'client-id'
          events: CaepSessionRevoked
          push-endpoint-urls: https://acme.example/ssf/*
      authorization-server:
        configured-clients-only: true     # a client that is not named is no receiver
  ```

  A client that is not named is a receiver of its client identifier with what the transmitter
  offers everybody, unless `configured-clients-only` is set. A receiver that names a client the
  authorization server does not have stops the application at startup. Receivers with a fixed
  token work next to them.
- **How the client authenticates is the business of the token endpoint.** The transmitter sees
  the access token only, so every method the authorization server offers works: a client secret
  in the header or the body, `client_secret_jwt`, `private_key_jwt`, a client certificate.
- **The scopes of the token say what it allows**, `ssf.manage` or `ssf.read`, see
  [What a receiver may do](#what-a-receiver-may-do). A token of the authorization server with
  neither is answered with 403.
- **The token has to be the client's own**, from the client credentials grant. A token a user
  got for the client, with the authorization code grant, is refused even with the scope
  (`oauth2.client-credentials-only`).
- **A token bound to its holder is accepted from that holder only.** One bound to a client
  certificate (RFC 8705, `cnf.x5t#S256`) needs that certificate in the TLS handshake of the
  request; one bound to a key (DPoP, RFC 9449, `cnf.jkt`) needs the `DPoP` authorization scheme
  and a proof for the method, the URL and the token, which is accepted once. A token bound in
  another way is refused: by another confirmation method (`jwk`, `jwe`, `kid`, `jku`, `osc`), or
  by none of the two. What else `cnf` holds is left aside, the `kc-jkt-type` Keycloak adds for
  instance. The certificate is the one the servlet container saw: where a proxy
  ends TLS, a certificate-bound token is refused.
- **Tokens are looked up** in the `OAuth2AuthorizationService` if the application declares one
  as a bean, which knows opaque and revoked tokens. Without that bean, as with the defaults of
  Spring Boot, access tokens have to be JWTs and are verified with the `JwtDecoder` of the
  authorization server; a revoked JWT is then accepted until it expires.
- **SETs are signed with the first RSA or EC key** of the `JWKSource` of the authorization
  server, so a receiver that trusts its ID tokens has one key to trust.
  `signing.jwk-location` names another.

The application says when something happened by calling `SsfTransmitter.publish`.
[`easyssf-transmitter-spring-boot-examples`](../easyssf-transmitter-spring-boot-examples) has such
an authorization server and a client that receives its events.

## Receivers of other authorization servers

The application need not be an authorization server. A receiver that is a client of another one
calls with an access token of that one. By default that is a JWT, and the transmitter verifies
it as a resource server does; for opaque tokens see
[token introspection](#opaque-tokens-and-revoked-ones-token-introspection). The receiver names the issuer of its tokens and its client:

```yaml
easyssf:
  transmitter:
    issuer: https://app.example
    receivers:
      acme:
        issuer-uri: https://login.acme.example      # keys from its metadata, or jwk-set-uri
        client-id: acme-ssf-client
        events: CaepSessionRevoked
```

or, where the application has that client as a Spring Security client registration of its own,
the registration, which stands for all three:

```yaml
spring.security.oauth2.client:
  registration.acme.client-id: acme-ssf-client
  provider.acme.issuer-uri: https://login.acme.example

easyssf.transmitter.receivers.acme.client-registration: acme
```

- **Only receivers that are named are let in**: the issuer and the client of a token have to be
  the ones of a receiver. A client identifier is unique at its issuer only; the same identifier
  at two issuers is two receivers.
- **The token has to be for the transmitter.** Its `aud` has to name the issuer of the
  transmitter, or one of `oauth2.audiences`. Without that, every token the client ever got from
  its authorization server would open the transmitter. Many authorization servers put no
  audience into a token unless they are told to; Keycloak needs an audience mapper.
- **The client is read from `client_id` or `azp`** (`oauth2.client-id-claims`); authorization
  servers do not agree on the claim.
- **Whether the client got the token for itself** is told by `sub`, which is the client then
  (RFC 9068, section 2.2). Authorization servers that show it in another way are named with
  `oauth2.client-token-claims`, the value a claim has to have; what is set takes the place of
  `sub`, so name it again if it is to hold too. For Keycloak, whose `sub` is the service account
  of the client:

  ```yaml
  easyssf.transmitter.oauth2.client-token-claims:
    preferred_username: "service-account-{client_id:lowercase}"   # in a JWT
    username: "service-account-{client_id:lowercase}"             # in an introspection response
  ```

  For one that has `gty`, `gty: client-credentials`. For an authorization
  server that shows it in another way, switch `oauth2.client-credentials-only` off.
- Scopes, and tokens bound to a certificate or a key, are checked as for the clients of an
  authorization server the application is itself.
- The metadata of the issuer is read when its first token comes, so the application starts
  without it. Tokens are verified offline: a revoked JWT is accepted until it expires, and an
  opaque token is not known. Both need the authorization server to be asked, see below.

### Opaque tokens and revoked ones: token introspection

A receiver that names the introspection endpoint of its authorization server (RFC 7662) has its
access tokens asked about there, with every request, in place of the verification of a JWT. The
transmitter calls the endpoint as a client of that authorization server, with its identifier and
secret in the `Authorization` header:

```yaml
easyssf:
  transmitter:
    receivers:
      acme:
        issuer-uri: https://login.acme.example
        client-id: acme-ssf-client
        introspection:
          uri: https://login.acme.example/oauth2/introspect
          client-id: transmitter
          client-secret: ${ACME_INTROSPECTION_SECRET}
```

Where the application has a Spring Security client registration at that authorization server, it
can be the client that asks, with the `client-authentication-method` of the registration:
`client_secret_basic`, `client_secret_post` or `client_secret_jwt` (an assertion signed with the
secret, which needs 32 bytes or more and is not sent then). The endpoint is the
`introspection_endpoint` of the metadata of its provider, which is there when the provider is
configured with `issuer-uri`; otherwise set `introspection.uri` as well. The assertion of
`client_secret_jwt` names the issuer of the authorization server as its audience, which newer
authorization servers expect; for one that expects the URL of its token endpoint or of its
introspection endpoint, as RFC 7523 was read before, set `introspection.client-assertion-audience`
to that URL.

```yaml
spring.security.oauth2.client:
  registration.acme-introspection:
    provider: acme
    client-id: transmitter
    client-secret: ${ACME_INTROSPECTION_SECRET}
    client-authentication-method: client_secret_post
    authorization-grant-type: client_credentials
  provider.acme.issuer-uri: https://login.acme.example

easyssf.transmitter.receivers.acme:
  issuer-uri: https://login.acme.example
  client-id: acme-ssf-client
  introspection.client-registration: acme-introspection
```

This registration is the transmitter at the authorization server of the receiver; it is not
`receivers.<name>.client-registration`, which is the receiver. A registration of another
authorization server than the `issuer-uri` of the receiver is refused at startup.

- **It holds for the authorization server**, not for one receiver: every receiver of that
  `issuer-uri` is asked about, and it is enough to say it at one of them.
- **The token has to be active**, for a client that is a receiver, and for the transmitter: the
  rules above hold for the response as they do for a JWT, `aud` included. An authorization server
  that leaves `aud` out of its introspection response gets no receiver in.
- **Every request is a call** to the authorization server, a poll every few seconds as well.
  `oauth2.introspection-cache-duration` keeps the answer for an active token for that long; a
  revoked token is accepted for that long at most. A refusal is never kept.
- **No answer, no access**: if the endpoint does not answer or answers with an error, the
  request is refused with `401`.
- **Which tokens the authorization server gets to see.** A JWT is shown to its issuer only. An
  opaque token does not say whose it is, so every bearer token that is no JWT and no token of
  `receivers.<name>.access-token` is shown to the authorization server that is asked, a token
  somebody made up as well. For that reason only one authorization server can be asked: with
  two, the token of the one would be shown to the other, and the application does not start. An
  application that can tell which token goes where declares its own
  `SsfReceiverAuthenticatorContribution` with an `IntrospectionSsfReceiverAuthenticator` each.
- The endpoint is called with the `SsfHttpClient` bean of the application if it has one. Another
  way to authenticate at the endpoint is an `SsfTokenIntrospector` in an
  `IntrospectionSsfReceiverAuthenticator` of your own, as a `SsfReceiverAuthenticatorContribution`.

An application adds further ways to know receivers with `SsfReceiverAuthenticatorContribution`
beans, which are asked next to the ones above.

## What a receiver may do

The CAEP Interoperability Profile 1.0, section 2.7 has two scopes, and the transmitter two levels
of access for them:

| Access | Scope | Allows |
|---|---|---|
| `read` | `ssf.read` | Read the configuration and the status of its streams, and poll them. |
| `manage` | `ssf.manage` | Everything: also create, change and delete streams, change their status, add and remove subjects, ask for verification. |

A request that needs more than the receiver has is answered with 403 and
`WWW-Authenticate: Bearer error="insufficient_scope"` (RFC 6750, section 3.1); credentials nobody
knows with 401. The profile does not name the poll endpoint; it is open to `read`, as getting the
events of its stream is what a receiver that may read is there for.

A receiver of the properties may do everything unless `receivers.<name>.access` is `read`. An
`SsfReceiverAuthenticator` of the application returns the access with the receiver,
`Result.of(receiver, access)`, and gets the whole request to decide: method, URL, headers and the
client certificate.

## Development without TLS

SSF requires https (SSF 1.0, section 7.2). A transmitter whose issuer is an `http` URL of a
loopback address (`http://localhost:9000`) is accepted all the same, for a developer's machine:
its endpoints are published with `http`.

SETs are pushed over https and nothing else (RFC 8935, section 5.1), whatever the issuer is. Where
the transmitter pushes without TLS has to be named, and a warning is logged at startup when it is:

```yaml
easyssf:
  transmitter:
    insecure-push-endpoint-urls:
      - http://localhost:9001/ssf/*            # one receiver on the same machine
      - http://host.docker.internal:8082/ssf/* # one in a container
    # or, to try things out: every http URL
    # insecure-push-endpoint-urls: http://*
```

A pattern is an `http` URL the push endpoint has to be, such a URL with `*` at its end that it has
to begin with, or `http://*` for all of them; scheme, host and port are always the ones of the
pattern. What a single receiver may name of these is `receivers.<name>.push-endpoint-urls`.

The same holds for the authorization servers of receivers: their metadata, their keys
(`jwk-set-uri`) and their introspection endpoint are read over https, or over http on this machine.
An authorization server that is reached without TLS in development, at the name of a container for
instance, has to be named, in patterns of the same form, and a warning is logged at startup:

```yaml
easyssf:
  transmitter:
    oauth2:
      insecure-urls:
        - http://keycloak:8080/*
```

What is read over http can be changed by whoever is on the way, and with the keys of an
authorization server so can every access token: not for production.

## Beans

Every part is a bean, and a bean of the same type in the application replaces it.

| Bean | Default | Replace it to |
|---|---|---|
| `SsfTransmitter` | built from the parts below | |
| `SsfTransmitterSettings` | the properties | compute the settings, the audience of a receiver for example |
| `SsfTransmitterAuthorizer` | none: everything is allowed; `AuthoritySsfTransmitterAuthorizer` with `administration.manage-authority` | decide who may operate the transmitter by your own rules |
| `SsfSetSigner` | the key of `signing.jwk-location`, or the one of the authorization server | sign in a KMS or HSM |
| `SsfReceiverAuthenticator` | the tokens of `receivers.*`, the clients of the authorization server the application is, the clients of other authorization servers, and every `SsfReceiverAuthenticatorContribution` | authenticate receivers in a way of its own |
| `SsfStreamStore`, `SsfStreamSubjectStore`, `SsfOutboxStore` | in the database if the application has a `JdbcTemplate`, else in memory | keep them elsewhere |
| `SsfTransmitterLock` | a row in the database, with the JDBC stores | another lock the instances share, for delivering in turns and for changing streams |
| `SsfJdbcDialect` | chosen by the name of the database | other SQL for the insert that ignores a duplicate and for the claim that passes over locked rows; it also hands out the statements below |
| `SsfTransmitterJdbcStatements` | what the dialect hands out | change single statements of the stores, see [The statements by name](../easyssf-transmitter-jdbc/README.md#the-statements-by-name) |
| `SsfTransmitterThreads` | virtual threads | say where the threads of the transmitter come from: its outbox timers, ticks and deliveries, and the check for streams that went quiet |
| `SsfTransmitterMetrics` | Micrometer, if there is a `MeterRegistry` | record in another way |
| `SsfSetPusher` | the HTTP client of the JDK | trust other certificates, use another client |
| `SsfSetDelivery` | the outbox, pushed from with retries and a backoff | deliver through a message broker |
| `SsfOutboxListener` | none; every bean is told | count what was delivered, tried again and given up |
| `SsfReceiverRegistrationStore` | in memory, or in the database with `jdbc.store-receivers`; with the receivers of `receivers.*` | keep receivers in a database, register them while the application runs |
| `SsfPollService` | answers at once from the outbox | hold poll requests, count what is fetched |
| `SseTransmitterMetadataProvider` | derived from the metadata of SSF 1.0 | publish other legacy metadata |
| `SsfTransmitterMetadataProvider`, `SsfSetFactory`, `SsfStreamEventFilter` | the ones of the library | publish other endpoints, change the claims of a SET, say which receiver may learn of which subject |
| `SsfPushEndpointPolicy` | https, and the patterns of the registration of the receiver | say where the transmitter pushes for a receiver; a bean replaces the rules of the library, `SsfPushEndpointPolicy.standard().and(...)` adds to them, for example `publicAddressesOnly()`, see [Where the transmitter pushes](../easyssf-transmitter/README.md#where-the-transmitter-pushes) |
| `SsfTransmitterObservations` | `MicrometerSsfTransmitterObservations` if there is an `ObservationRegistry`, nothing otherwise | trace with something else, or name the observations differently |
| `SsfPushAuthorizer` | sends the `Authorization` header of the stream | authorize pushes in another way; set on the pusher of the starter and on an `SsfSetPusher` bean of the application that is an `SsfHttpSetPusher` and was given no authorizer of its own. See [Authorizing a push](../easyssf-transmitter/README.md#authorizing-a-push) |
| `SsfSecretStore` | keeps the `authorization_header` of a stream with the stream, in clear text | keep it in a vault (Spring Vault, for example) and a reference with the stream, see [The header of a push](../easyssf-transmitter/README.md#the-header-of-a-push) |
| `SsfSubjectMapper` | hands every subject on as it is | give every receiver identifiers of its own (pairwise subject identifiers), see [Subjects as a receiver knows them](../easyssf-transmitter/README.md#subjects-as-a-receiver-knows-them) |
| `SsfEventMapper` | hands every payload on as it is | map subjects inside the payload of an event with the same mapper, leave members out for a receiver |
| `SsfTransmitterCustomizer` | none | set what has no bean: a listener for verification requests, the executor of the pushes |
| `SsfTransmitters` | every `SsfTransmitter` bean | |
| `SsfTransmitterEndpoints`, `SsfTransmitterMvcEndpoints` | | |

## Several transmitters, one per tenant

The properties describe one transmitter. An application with tenants has a transmitter for each,
in one of two ways:

- **`SsfTransmitter` beans**, built with the shared store beans, for tenants that are known when
  the application starts. All of them are in the `SsfTransmitters` bean, where further ones are
  registered and unregistered while the application runs.
- **A `SsfTransmitterResolver` bean**, for tenants that are kept elsewhere, in a database for
  example. It takes the place of `SsfTransmitters` and is asked with the issuer of every request,
  so it should cache.

```java
@Bean
SsfTransmitter acme(SsfStreamStore streams, SsfStreamSubjectStore subjects, SsfOutboxStore outbox) {
    return SsfTransmitter.builder(SsfTransmitterSettings.builder("https://idp.example/tenants/acme").build(), acmeSigner())
        .streamStore(streams)
        .subjectStore(subjects)
        .outboxStore(outbox)
        .build();
}
```

Either way the application declares its **`SsfReceiverAuthenticator`**, which is asked with the
issuer that is called and answers for the receivers of that tenant.
`SsfReceiverAuthenticator.forIssuer` binds an authenticator to one issuer and `anyOf` puts
several together. The receivers of the properties, and the clients of an authorization server,
are the receivers of the transmitter of the properties only: where the application has several
transmitters and no authenticator of its own, nobody is authenticated, as a receiver of one tenant
must not become a receiver of all.

A tenant that leaves takes its streams along with `transmitter.streamManagementService().deleteStreams()`
before it is unregistered and closed.

No path and no security rule is added per tenant: a request is one for a transmitter when its URL
is below the issuer of one that is known at that moment.
[`example-multi-tenant-transmitter`](../easyssf-transmitter-spring-boot-examples/README.md#several-tenants)
shows tenants that are added and removed while the application runs.

## In an application that is a receiver as well

The starter stands next to [`easyssf-receiver-spring-boot-starter`](../easyssf-receiver-spring-boot-starter):
an application that hears from its identity provider under `easyssf.receiver` and tells the
services behind it under `easyssf.transmitter`. The two share no property, bean or path; an
`SsfEventHandler` of the application publishes what it wants to pass on. See
[`example-relay`](../easyssf-transmitter-spring-boot-examples/README.md#receiver-and-transmitter-in-one).

## What is not there yet

- Ways for the transmitter to authenticate at an introspection endpoint that need no client
  secret: `private_key_jwt`, a client certificate.
- An instance of the event types per transmitter: aliases are registered for the whole
  application.
- A signing key in PEM format or from an SSL bundle.
- WebFlux.
