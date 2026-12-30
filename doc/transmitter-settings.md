# Settings of the Spring Boot transmitter

Every property of `easyssf-transmitter-spring-boot-starter` with its default, grouped by what it is
for. The [README of the starter](../easyssf-transmitter-spring-boot-starter/README.md) explains the
features behind them, and [transmitter.md](transmitter.md) is the tour. The transmitter is not
released yet, so these may still change.

A transmitter needs its issuer and at least one receiver. Without a signing key it generates one
at startup, which is for development only:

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

"(none)" as a default means the property is not set unless you set it.

## The transmitter

What it is and what it offers; this is what its metadata is made of.

| Property | Default | |
|---|---|---|
| `easyssf.transmitter.enabled` | `true` | Whether the transmitter is enabled. |
| `easyssf.transmitter.issuer` | (none) | The issuer, an https URL without query, fragment and user information; `http` for a loopback address, see [Development without TLS](../easyssf-transmitter-spring-boot-starter/README.md#development-without-tls). Without it there is no transmitter of the properties. |
| `easyssf.transmitter.events-supported` | every CAEP, RISC and SCIM event type easyssf knows | The event types the transmitter can deliver, as URIs or aliases, or the name of a family for all its event types (`caep`, or one of `easyssf.event-families`). An event type of the application is offered when it is named here, by its URI or by an alias registered with `SsfEventTypes.registerAlias`. |
| `easyssf.transmitter.delivery-methods` | `push`, `poll` | The delivery methods a receiver may ask for. |
| `easyssf.transmitter.default-subjects` | `all` | `all`: a stream gets the events of all subjects but the ones its receiver removes. `none`: only of the ones it adds (SSF 1.0, section 7.1). |
| `easyssf.transmitter.subject-management-enabled` | `true` | Whether receivers add subjects to their streams and remove them. `false`: the transmitter has no Add Subject and no Remove Subject Endpoint (404) and its metadata names none, which SSF 1.0, section 7.1 allows; With `default-subjects` `none` a stream then gets the events of the subjects the application registers for it itself only, which a warning says at the start. Subjects that were registered before stay in effect. |
| `easyssf.transmitter.match-subjects-by-origin` | `false` | Whether a `uri` subject without a path that a receiver added or removed stands for every `uri` subject under it: with `wimse://trust.example.com` a stream gets, or no longer gets, the events about `wimse://trust.example.com/workload/payment`. For transmitters whose subjects are workload identifiers in trust domains; not part of the subject matching of SSF 1.0, section 8.1.3.1. Rules of the application are `SsfSubjectMatcher` beans, which add to it, see [the limits of the transmitter](../easyssf-transmitter/README.md). |
| `easyssf.transmitter.authorization-schemes` | `urn:ietf:rfc:6750` | The `spec_urn` values published in the metadata (SSF 1.0, section 7.1.1). |
| `easyssf.transmitter.max-poll-events` | `100` | The most SETs one poll response carries. |
| `easyssf.transmitter.max-set-size` | `65535B` | How large a signed SET may be. An event that makes a larger one is refused when it is published (`IllegalArgumentException`). The default, 64 KB less a byte, is what the outbox holds on MySQL and MariaDB; a larger value needs `PAYLOAD` to be `MEDIUMTEXT` there, and receivers that take it (the receiver of this library takes 256 KB in a push). |
| `easyssf.transmitter.profiles` | `ssf-1-0` | The versions of the protocol the transmitter speaks; with `sse-caep` also the legacy one, see [the legacy profile](../easyssf-transmitter/README.md#the-legacy-profile-sse). |

## Receivers

One entry per receiver under `easyssf.transmitter.receivers.<name>`. See [What a receiver may do](../easyssf-transmitter-spring-boot-starter/README.md#what-a-receiver-may-do).

| Property | Default | |
|---|---|---|
| `easyssf.transmitter.receivers.<name>.access-token` | (none) | The bearer token of the receiver (RFC 6750). Without it the receiver is a client of the authorization server the application is. |
| `easyssf.transmitter.receivers.<name>.client-id` | the name | The OAuth 2.0 client that is this receiver. |
| `easyssf.transmitter.receivers.<name>.issuer-uri` | (none) | For a client of another authorization server: its issuer, the `iss` of the access tokens. |
| `easyssf.transmitter.receivers.<name>.jwk-set-uri` | from the metadata of the issuer | Where the keys of that authorization server are. |
| `easyssf.transmitter.receivers.<name>.introspection.uri` | (none) | The introspection endpoint (RFC 7662) of that authorization server. With it its access tokens are asked about rather than verified as JWTs, for all receivers of that issuer: opaque tokens work and a revoked one is refused. `https`, or `http` on this machine. |
| `easyssf.transmitter.receivers.<name>.introspection.client-id` | (none) | The client the transmitter is at that authorization server, to call the introspection endpoint with `client_secret_basic`. |
| `easyssf.transmitter.receivers.<name>.introspection.client-secret` | (none) | The secret of that client. |
| `easyssf.transmitter.receivers.<name>.introspection.client-registration` | (none) | A Spring Security client registration in place of `client-id` and `client-secret`: the endpoint is called as that client, with its `client-authentication-method`, and is read from the metadata of its provider unless `uri` is set. |
| `easyssf.transmitter.receivers.<name>.introspection.client-assertion-audience` | the `issuer-uri` | Who the assertion of a client registration with `client_secret_jwt` is for, its `aud`. An authorization server that expects the URL of its token endpoint or of its introspection endpoint there gets that URL here. |
| `easyssf.transmitter.receivers.<name>.client-registration` | (none) | A Spring Security client registration that stands for `issuer-uri`, `jwk-set-uri` and `client-id`. |
| `easyssf.transmitter.receivers.<name>.events` | all supported | The event types the receiver may get, named as in `events-supported`. |
| `easyssf.transmitter.receivers.<name>.delivery-methods` | all offered | The delivery methods the receiver may ask for. |
| `easyssf.transmitter.receivers.<name>.push-endpoint-urls` | any https URL | Where the transmitter may push its SETs: exact URLs, or URLs with `*` at the end, e.g. `https://receiver.example/ssf/*`. |
| `easyssf.transmitter.receivers.<name>.audience` | the name | The `aud` of the SETs for the receiver. |
| `easyssf.transmitter.receivers.<name>.access` | `manage` | The most the receiver may do: `manage` everything, or `read`, see [What a receiver may do](../easyssf-transmitter-spring-boot-starter/README.md#what-a-receiver-may-do). |
| `easyssf.transmitter.receivers.<name>.profile` | `ssf-1-0` | The version of the protocol the receiver speaks. |
| `easyssf.transmitter.receivers.<name>.min-verification-interval` | the one of the transmitter | How long this receiver has to wait between two verification requests. `0` for no limit. |
| `easyssf.transmitter.receivers.<name>.inactivity-timeout` | the one of the transmitter | How long this receiver may stay away from its stream; `0` for as long as it likes. What becomes of the stream then is `easyssf.transmitter.inactivity-action`, for all receivers. |
| `easyssf.transmitter.receivers.<name>.default-stream-status` | `enabled` | The status a stream of this receiver has when it was created: `enabled`, `paused` (what is published meanwhile is kept for it) or `disabled` (it is not). A stream that is not created enabled is enabled through the stream administration, or by its receiver. |
| `easyssf.transmitter.receivers.<name>.verify-stream-after-creation` | the one of the transmitter | Whether a stream of this receiver gets a verification event when it was created. |
| `easyssf.transmitter.receivers.<name>.verification-regardless-of-status` | `false` | Whether a stream of this receiver gets a verification event also while it is paused or disabled, as Keycloak sends them; something the two sides agree on before the receiver creates its stream. By default the transmitter keeps to SSF 1.0, section 8.1.2, as the conformance suite reads it: a paused stream gets the verification event when it is enabled, a disabled one gets none. |
| `easyssf.transmitter.receivers.<name>.trace-propagation` | `false` | Whether the pushes to this receiver carry the trace context of the transmitter (`traceparent`), so that the receiver continues the trace of the event. It tells the receiver the trace identifiers of the transmitter. See [Tracing](../easyssf-transmitter/README.md#tracing). |

## Access tokens of receivers

For receivers that are OAuth 2.0 clients. See [With Spring Authorization Server](../easyssf-transmitter-spring-boot-starter/README.md#with-spring-authorization-server) and [Receivers of other authorization servers](../easyssf-transmitter-spring-boot-starter/README.md#receivers-of-other-authorization-servers).

| Property | Default | |
|---|---|---|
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

## Streams and verification

| Property | Default | |
|---|---|---|
| `easyssf.transmitter.min-verification-interval` | `60s` | How long a receiver has to wait between two verification requests for a stream; a request that comes sooner is answered with 429. `0` for no limit. |
| `easyssf.transmitter.verify-stream-after-creation` | `false` | Whether a stream gets a verification event when it was created, without its receiver asking and so without a `state` (SSF 1.0, section 8.1.4). Some receivers wait for that event and never ask for one, Apple Business Manager among them. Not counted for `min-verification-interval`. |
| `easyssf.transmitter.verify-stream-after-creation-delay` | `1500ms` | How long that verification event waits before it is pushed, so that it does not arrive before the receiver has the answer that tells it its stream. `0` to push it at once. |
| `easyssf.transmitter.stream-per-delivery-method` | `false` | Whether a receiver may have a stream that is pushed to and a stream it polls, with different event types, rather than one stream. |
| `easyssf.transmitter.inactivity-timeout` | (none) | How long a receiver may stay away from its stream: no poll and no call to the stream management API. Published as `inactivity_timeout` (SSF 1.0, section 8.1.1). Without it streams do not expire. |
| `easyssf.transmitter.inactivity-action` | `pause` | What becomes of a stream whose receiver stayed away for that long: `pause`, `disable` or `delete`. See [Receivers that went quiet](../easyssf-transmitter/README.md#receivers-that-went-quiet). |

## Where it pushes

See [Development without TLS](../easyssf-transmitter-spring-boot-starter/README.md#development-without-tls).

| Property | Default | |
|---|---|---|
| `easyssf.transmitter.insecure-push-endpoint-urls` | none | Patterns of the `http` URLs the transmitter pushes SETs to; without them it pushes over https only. For development: `http://localhost:9001/ssf/*`, or `http://*` for any. See [Development without TLS](../easyssf-transmitter-spring-boot-starter/README.md#development-without-tls). |
| `easyssf.transmitter.public-push-endpoints-only` | `false` | Whether the transmitter pushes to public addresses only: a push endpoint whose host is, or leads to, a loopback, private or link-local address is refused, when a stream is created and before every push. Adds to an `SsfPushEndpointPolicy` bean of the application. See [Where the transmitter pushes](../easyssf-transmitter/README.md#where-the-transmitter-pushes). |

## Signing

See [Changing the signing key](../easyssf-transmitter-spring-boot-starter/README.md#changing-the-signing-key).

| Property | Default | |
|---|---|---|
| `easyssf.transmitter.signing.jwk-location` | a key generated at startup | The private signing key as a JWK in a JSON file, RSA or EC. |
| `easyssf.transmitter.signing.jwk-set-location` | (none) | Several keys as a JWK Set in a JSON file, in place of `jwk-location`: the first private key signs, all keys are published. See [Changing the signing key](../easyssf-transmitter-spring-boot-starter/README.md#changing-the-signing-key). |

## Endpoints

See [Endpoints](../easyssf-transmitter-spring-boot-starter/README.md#endpoints).

| Property | Default | |
|---|---|---|
| `easyssf.transmitter.endpoints.enabled` | `true` | Whether the application serves the endpoints with Spring MVC. |
| `easyssf.transmitter.endpoints.max-request-size` | `256KB` | The largest request body the endpoints read; a larger one is answered with 413. |
| `easyssf.transmitter.endpoints.cors.enabled` | `true` | Whether the metadata and the JWK Set may be read from a page of another origin (CORS): they are answered with `Access-Control-Allow-Origin: *`, and a preflight request for them is answered. The endpoints a receiver authenticates for never permit it. |
| `easyssf.transmitter.endpoints.security.enabled` | `true` | Whether a security filter chain lets receivers through to the endpoints. |

## Outbox and delivery

See [Delivery, the database and metrics](../easyssf-transmitter-spring-boot-starter/README.md#delivery-the-database-and-metrics).

| Property | Default | |
|---|---|---|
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

## Database

| Property | Default | |
|---|---|---|
| `easyssf.transmitter.jdbc.enabled` | `true` | Whether streams, their subjects and undelivered SETs are kept in the database if the application has a `JdbcTemplate`. Otherwise in memory. |
| `easyssf.transmitter.jdbc.initialize-schema` | `embedded` | When the tables are created and brought to the schema of the release, by the numbered migration scripts of `easyssf-transmitter-jdbc`: `embedded` for embedded databases only, `always` or `never`. With `never` the application stops if a table is missing, or if the version table of the library says the tables are behind; an installation that applies the scripts with a migration tool has no such table. See [Versions of the schema](../easyssf-transmitter-jdbc/README.md#versions-of-the-schema). |
| `easyssf.transmitter.jdbc.table-prefix` | `EASYSSF_` | The prefix of the table names. |
| `easyssf.transmitter.jdbc.database` | the one the JDBC driver names | The database to take the one of the application for, where it is compatible with another and its driver reports a name of its own: `postgresql`, `mysql`, `mariadb`, `oracle`, `sqlserver` or `h2`. The tables and statements are the ones of that database; `mariadb` also for a MariaDB server behind the driver of MySQL, which reports MySQL. |
| `easyssf.transmitter.jdbc.store-receivers` | `false` | Whether the receivers are kept in the database as well; the receivers of `receivers.*` are written there on startup. |

## Administration

See [Who may operate the transmitter](../easyssf-transmitter-spring-boot-starter/README.md#who-may-operate-the-transmitter).

| Property | Default | |
|---|---|---|
| `easyssf.transmitter.administration.manage-authority` | (none) | The authority of Spring Security that allows operating the transmitter: changing streams and the outbox, and looking at them (`ROLE_SSF_ADMIN`, `SCOPE_ssf.admin`). Without it nothing is checked, see [Who may operate the transmitter](../easyssf-transmitter-spring-boot-starter/README.md#who-may-operate-the-transmitter). |
| `easyssf.transmitter.administration.read-authority` | (none) | The authority that allows looking only. Needs `manage-authority`. |

## Metrics and tracing

The health indicator is switched off with `management.health.easyssf-transmitter.enabled=false`.
The actuator endpoint of the outbox is configured like any other, under
`management.endpoint.easyssfoutbox.*`.

| Property | Default | |
|---|---|---|
| `easyssf.transmitter.metrics.enabled` | `true` | Whether the transmitter is measured with Micrometer if the application has a `MeterRegistry`. |
| `easyssf.transmitter.metrics.outbox-counts-max-age` | `10s` | For how long the gauge of the outbox answers with what it read last, so that frequent scrapes do not query the outbox every time. |
| `easyssf.transmitter.observations.enabled` | `true` | Whether the publication of an event, the SETs queued for it and their pushes are observed with Micrometer if the application has an `ObservationRegistry`, so that a tracer shows them as one trace. See [Tracing](../easyssf-transmitter/README.md#tracing). |

## Event types

Shared with a receiver in the same application.

| Property | Default | |
|---|---|---|
| `easyssf.event-aliases.<alias>` | (none) | Aliases for event type URIs of the application, usable wherever an event type is named. Not at `easyssf.transmitter.*`, as they are the same for a receiver of the application, whose starter reads the same property. |
| `easyssf.event-families.<name>` | (none) | A family of event types of the application, or of a profile that is still a draft, by the name it is referred to with: `.namespace`, what the URIs of its event types start with, ending in `/` or `:`, and `.event-types`, its event types by what follows the namespace (`workload-disabled`), each of which gets an alias (`WiseWorkloadDisabled`). The name of the family stands for all of them in `events-supported` and in the `events` of a receiver. Shared with a receiver of the application like the aliases. |
