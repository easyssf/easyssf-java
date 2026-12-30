# Settings of the Spring Boot receiver

Every property of `easyssf-receiver-spring-boot-starter` with its default, grouped by what it is
for. The [README of the starter](../easyssf-receiver-spring-boot-starter/README.md) explains the
features behind them, and [receiver.md](receiver.md) is the tour.

Most applications set only a few. A receiver that is pushed to needs the issuer of its transmitter,
the audience it expects and the header the transmitter authenticates with:

```yaml
easyssf:
  receiver:
    transmitter-issuer: https://idp.example/realms/demo
    expected-audience: https://my-app.example
    push:
      expected-auth-header: Bearer ${SSF_PUSH_SECRET}
```

"(none)" as a default means the property is not set unless you set it.

## The transmitter

Who sends the events, and how they are delivered.

| Property | Default | |
|---|---|---|
| `easyssf.receiver.enabled` | `true` | Switches the receiver off entirely when `false`. |
| `easyssf.receiver.transmitter-issuer` | (none) | Issuer of the transmitter, must match `iss` of every SET. An `https` URL without query, fragment or user information; `http` only on loopback addresses or with `allow-insecure-http`. Required unless transmitters are configured by name. |
| `easyssf.receiver.transmitters.<name>.*` | (none) | Further transmitters, see [Several transmitters](../easyssf-receiver-spring-boot-starter/README.md#several-transmitters): every property of a transmitter, from `transmitter-issuer` to `set-validation.*`, under its name. |
| `easyssf.receiver.transmitter-metadata-url` | derived | By default `<host>/.well-known/ssf-configuration<issuer-path>` (SSF 1.0, section 7.2), falling back to `<issuer>/.well-known/ssf-configuration`. |
| `easyssf.receiver.transmitter-jwks-url` | from metadata | Skips metadata discovery when set. Without stream management nothing else retrieves the metadata then, so the `critical_subject_members` of the transmitter are not known and not checked. |
| `easyssf.receiver.allow-insecure-http` | `false` | Accepts `http` for the transmitter issuer, the endpoints it publishes and the poll endpoint on any host, with a warning on startup. For development only. |
| `easyssf.receiver.expected-audience` | (none) | Every SET must contain it in `aud`. Without it the audience of the stream the receiver registers or looks up (`stream.management=receiver`, `stream.id`) is required instead, once the stream is known. One of the two, or `set-validation.allow-any-audience`, is required: a receiver that cannot know the audience of its SETs does not start. |
| `easyssf.receiver.subject-issuers` | (none) | Issuers the transmitter is responsible for besides its own: its events only take effect on the sessions and access tokens of users of these issuers, see [Tenants](../easyssf-receiver-spring-boot-starter/README.md#tenants). To set when the transmitter is not the identity provider that issues the tokens. |
| `easyssf.receiver.delivery-method` | `push` | `push` or `poll`. |
| `easyssf.receiver.understood-subject-members` | `user, session, device, application, tenant, org_unit, group` | The members of a complex subject the application interprets; a SET with a member the transmitter declared critical that is not listed is rejected. |

## Push endpoint

For `delivery-method: push`, the default. See [Push endpoint](../easyssf-receiver-spring-boot-starter/README.md#push-endpoint).

| Property | Default | |
|---|---|---|
| `easyssf.receiver.push.enabled` | `true` | |
| `easyssf.receiver.push.endpoint-path` | `/ssf/push` | |
| `easyssf.receiver.push.endpoints` | `shared` | `shared`: one push endpoint for all transmitters at `endpoint-path`. `per-transmitter`: one for each transmitter that delivers by push, at `endpoint-path` followed by its name (`/ssf/push/default`, `/ssf/push/<name>`), which checks the header of that transmitter before it reads the body and only accepts its SETs. `both`: all of them. See [An endpoint per transmitter](../easyssf-receiver-spring-boot-starter/README.md#an-endpoint-per-transmitter). |
| `easyssf.receiver.push.expected-auth-header` | (none) | Exact `Authorization` header value the transmitter must send. |
| `easyssf.receiver.push.delivery-endpoint-url` | (none) | How the transmitter reaches the push endpoint, for a stream managed by the receiver. |
| `easyssf.receiver.push.security.enabled` | `true` | Dedicated `SecurityFilterChain` for the push endpoint. |

## Polling

For `delivery-method: poll`. See [POLL delivery](../easyssf-receiver-spring-boot-starter/README.md#poll-delivery).

| Property | Default | |
|---|---|---|
| `easyssf.receiver.poll.endpoint-url` | from the stream | Held to the same `https` rule as the transmitter issuer. |
| `easyssf.receiver.poll.auto-startup` | `true` | |
| `easyssf.receiver.poll.interval` | `30s` | |
| `easyssf.receiver.poll.initial-delay` | `1s` | |
| `easyssf.receiver.poll.max-events` | `100` | SETs per request. |
| `easyssf.receiver.poll.allow-empty-response` | `false` | Takes a poll response with an empty body or without the `sets` member for a response without SETs. RFC 8936, section 2.3 requires an empty `sets` object, so such an answer fails the poll by default; only for a transmitter that does not follow the RFC there, with a warning when it first happens. A `sets` member that is not a JSON object fails the poll in any case. |
| `easyssf.receiver.poll.long-polling` | `false` | Keep one request outstanding that the transmitter holds until SETs are available, instead of polling every `interval`. |
| `easyssf.receiver.poll.long-polling-hold` | `30s` | How long the transmitter holds a long poll request, agreed with it; the request waits that long plus a margin. |
| `easyssf.receiver.poll.rate-limit.fallback-backoff` | (none) | Pause after a `429` without `Retry-After`; unset, the next poll comes at the regular interval. |
| `easyssf.receiver.poll.rate-limit.max-backoff` | `5m` | Longest pause a `Retry-After` header or the fallback can cause. |

## The stream

Whether the application creates its stream itself. See [Stream management](../easyssf-receiver-spring-boot-starter/README.md#stream-management).

| Property | Default | |
|---|---|---|
| `easyssf.receiver.stream.management` | `transmitter` | `receiver` makes the application create or update its stream on startup. |
| `easyssf.receiver.stream.id` | (none) | Stream created at the transmitter, looked up on startup. |
| `easyssf.receiver.stream.events-requested` | `CaepSessionRevoked`, `CaepCredentialChange` | For a stream managed by the receiver: event types by alias or URI, and the name of a family for all its event types (`caep`, `risc`, `scim`, or one of `easyssf.event-families`). |
| `easyssf.receiver.stream.description` | (none) | For a stream managed by the receiver. |
| `easyssf.receiver.stream.delete-on-shutdown` | `false` | For a stream managed by the receiver. Single instance only: the stream is shared, see [Stream management](../easyssf-receiver-spring-boot-starter/README.md#stream-management). |

## Access token for the transmitter

Stream management and polling call the transmitter with an access token. See [Calling the transmitter](../easyssf-receiver-spring-boot-starter/README.md#calling-the-transmitter).

| Property | Default | |
|---|---|---|
| `easyssf.receiver.transmitter-access-token` | (none) | Static access token for stream management and polling. |
| `easyssf.receiver.oauth2.client-registration` | (none) | Name of a client registration under `spring.security.oauth2.client.registration` whose token endpoint, client id and client secret the receiver uses, in place of the three properties below; what is set there besides wins. A registration with `client_secret_post` also makes the receiver authenticate that way, even where `client-authentication-method` is set to `basic`, which is its default. The scopes are not taken over. Needs `spring-security-oauth2-client`. |
| `easyssf.receiver.oauth2.token-uri` | (none) | Token endpoint for the client credentials grant. `https`, or `http` on the loopback interface, unless `allow-insecure-http` is set: the client secret or assertion is sent there. |
| `easyssf.receiver.oauth2.client-id` / `client-secret` | (none) | No secret with `private-key-jwt`, `client-assertion` and `tls-client-auth`; the client id is optional with `client-assertion`. |
| `easyssf.receiver.oauth2.scopes` | (none) | |
| `easyssf.receiver.oauth2.client-authentication-method` | `basic` | `basic` (`client_secret_basic`), `post` (`client_secret_post`), `private-key-jwt` (a JWT signed with `private-key-jwt.private-key`), `client-assertion` (a JWT of the platform, from `client-assertion.file` or a `SsfClientAssertionProvider` bean) or `tls-client-auth` (RFC 8705, with the client certificate of `easyssf.receiver.http.ssl.bundle`). |
| `easyssf.receiver.oauth2.private-key-jwt.private-key` | (none) | RSA or EC private key in PEM format to sign the client assertion with: a location (`file:`, `classpath:`) or the PEM content. |
| `easyssf.receiver.oauth2.private-key-jwt.private-key-password` | (none) | Password of an encrypted private key. |
| `easyssf.receiver.oauth2.private-key-jwt.key-id` | (none) | `kid` header of the client assertion. |
| `easyssf.receiver.oauth2.private-key-jwt.certificate` | (none) | Certificate of the private key in PEM format, a location or the PEM content: the client assertion names it in its `x5t#S256` header, for an authorization server that finds the key by its certificate, such as Microsoft Entra ID. |
| `easyssf.receiver.oauth2.private-key-jwt.algorithm` | by the key | `RS256` for an RSA key, `ES256`, `ES384` or `ES512` for an EC key; `RS384`, `RS512`, `PS256`, `PS384` or `PS512` can be set for an RSA key. |
| `easyssf.receiver.oauth2.private-key-jwt.audience` | the token endpoint | `aud` of the client assertion. |
| `easyssf.receiver.oauth2.client-assertion.file` | (none) | File with the JWT to authenticate with, read for every token request, such as a projected Kubernetes service account token. |
| `easyssf.receiver.oauth2.expiry-safety-window` | `30s` | How long before its expiry an access token is renewed, at most a quarter of its lifetime. |
| `easyssf.receiver.oauth2.additional-parameters.*` | (none) | Form parameters sent with the token request in addition to the grant. |

## HTTP client

How the receiver calls the transmitter.

| Property | Default | |
|---|---|---|
| `easyssf.receiver.http.use-rest-client` | `true` | Call the transmitter with the `RestClient` of the application if it has a `RestClient.Builder`. |
| `easyssf.receiver.http.connect-timeout` / `read-timeout` | `5s` | Calls to the transmitter. Unset, `spring.http.clients.*` applies to the `RestClient` before the 5 seconds do. |
| `easyssf.receiver.http.user-agent` | default of the HTTP client | `User-Agent` header for calls to the transmitter. |
| `easyssf.receiver.http.max-response-size` | `4MB` | Largest response body accepted from the transmitter (metadata, JWK Set, stream configuration, poll response); a larger one fails the call. |
| `easyssf.receiver.http.ssl.bundle` | (none) | Name of the SSL bundle (`spring.ssl.bundle.*`) for calls to the transmitter and the token endpoint: trust material and, for mutual TLS, the client certificate. Unset, `spring.http.clients.ssl.bundle` applies to the `RestClient` and the default of the JDK otherwise. |

## Validation of SETs

What a SET has to satisfy beyond a valid signature.

| Property | Default | |
|---|---|---|
| `easyssf.receiver.set-validation.accepted-algorithms` | `RS256`, `RS384`, `RS512`, `PS256`, `PS384`, `PS512`, `ES384`, `ES512` | JWS algorithms accepted for SETs. `ES256`, `ES256K`, `EdDSA` and `Ed25519` are on 256-bit elliptic curves, which are being deprecated for JOSE: they are accepted only when listed, with a warning in the log. |
| `easyssf.receiver.set-validation.min-rsa-key-size` | `2048` | `0` disables the check. Set `3072` where the transmitter signs with such a key. |
| `easyssf.receiver.set-validation.require-type-header` | `true` | Requires `typ: secevent+jwt`. |
| `easyssf.receiver.set-validation.subject-compatibility` | `strict-ssf-1-0` | Requires the top-level `sub_id` claim of SSF 1.0. `legacy` accepts SETs of transmitters following earlier drafts, which put the subject into the event. |
| `easyssf.receiver.set-validation.clock-skew` | `60s` | Tolerance for `iat` in the future. |
| `easyssf.receiver.set-validation.max-age` | (none) | How long ago a SET may have been issued (`iat`); an older one is refused with `invalid_request`. Not set: any age. A transmitter delivers a SET again that could not be delivered, with the `iat` it had, so the value has to be longer than the transmitter keeps trying. |
| `easyssf.receiver.set-validation.event-max-age.<event>` | (none) | The same for the SETs with an event of one type, by its alias or URI, of one family (`caep`, `risc`, `scim`, `ssf`, or one of `easyssf.event-families`), or of an application, by what the URIs of its event types start with, ending in `/` or `:` (`"[https://events.example/billing/]"`), in place of `max-age`: the event type comes before such a start, that before its family, and that before `max-age`. A SET with several events is held to the shortest. A name that is none of these stops the start. An alias is found whatever its case is, as an environment variable does not keep it (`EASYSSF_RECEIVER_SETVALIDATION_EVENTMAXAGE_CAEPSESSIONREVOKED`). What else an application demands of a SET, by event type, family or transmitter, is a `SsfSetPolicy` bean: it is asked about every SET that is verified and refuses one with a `SsfSetVerificationException`. |
| `easyssf.receiver.set-validation.allow-any-audience` | `false` | Accepts SETs whatever their `aud` when neither `expected-audience` nor a registered or looked-up stream tells the audience, with a warning on startup. SETs the transmitter issued for other receivers are then accepted as well; only for a transmitter that sends no `aud`. |

## De-duplication

How the receiver remembers the SETs it handled.

| Property | Default | |
|---|---|---|
| `easyssf.receiver.dedup.enabled` | `true` | |
| `easyssf.receiver.dedup.capacity` | `10000` | Size of the in-memory `jti` store. |
| `easyssf.receiver.dedup.retention` | `7d` | How long the JDBC store remembers a processed SET. |
| `easyssf.receiver.dedup.lease` | `60s` | How long a SET counts as being handled by the instance that claimed it without renewing the claim, which it does every third of this time while its handlers run. |

## Database

State in the database of the application. See [Keeping state in the database](../easyssf-receiver-spring-boot-starter/README.md#keeping-state-in-the-database).

| Property | Default | |
|---|---|---|
| `easyssf.receiver.jdbc.enabled` | `true` | Keep state in the database if the application has a `JdbcTemplate`. |
| `easyssf.receiver.jdbc.initialize-schema` | `embedded` | When the tables are created and brought to the schema of the release by its numbered migrations: `embedded` for embedded databases only, `always` or `never`. With `never` the application stops if a table is missing or the version table says the tables are behind. |
| `easyssf.receiver.jdbc.table-prefix` | `EASYSSF_` | Prefix of the table names. |
| `easyssf.receiver.jdbc.database` | the one the JDBC driver names | The database to take the one of the application for, where it is compatible with another and its driver reports a name of its own: `postgresql`, `mysql`, `mariadb`, `oracle`, `sqlserver` or `h2`. The tables and statements are the ones of that database; `mariadb` also for a MariaDB server behind the driver of MySQL, which reports MySQL. |
| `easyssf.receiver.jdbc.cleanup-interval` | `15m` | How often expired rows are purged; `0` turns it off. |
| `easyssf.receiver.jdbc.ack-retention` | `7d` | How long the JDBC store keeps a poll acknowledgement no request managed to deliver. |
| `easyssf.receiver.jdbc.ack-delete-batch-size` | `100` | How many delivered acknowledgements one `DELETE` of the JDBC store removes at once. |

## Resource server

See [Use case: resource server](../easyssf-receiver-spring-boot-starter/README.md#use-case-resource-server).

| Property | Default | |
|---|---|---|
| `easyssf.receiver.resource-server.enabled` | `true` | |
| `easyssf.receiver.resource-server.event-types` | `CaepSessionRevoked` | Events that revoke access tokens. `CaepSessionRevoked` revokes the tokens of the session its subject names; every other event revokes all tokens of the user issued before it, even if its subject names a session as well. |
| `easyssf.receiver.resource-server.revocation-ttl` | `24h` | At least the maximum lifetime of the tokens it guards. |

## OIDC client and event actions

What an event does to the local sessions. See [Use case: OIDC client](../easyssf-receiver-spring-boot-starter/README.md#use-case-oidc-client).

| Property | Default | |
|---|---|---|
| `easyssf.receiver.oidc-client.enabled` | `true` | |
| `easyssf.receiver.event-actions.<event>` | `CaepSessionRevoked: terminate-session`, `CaepCredentialChange: logout-user` | What an event does. To the local sessions of an application that logs users in (`oidc-client`): `terminate-session` (the session it names, or all sessions of the user if it names none), `logout-user` (the session it names, if any, and all sessions of the user), `require-authentication` (the login is taken out of the session, which stays). In any application: `log` (logged with its subject), `ignore`, or the name of a `SsfEventAction` bean of the application. An action for sessions that the configuration maps an event to is not applied in an application that logs no users in, and a warning says so at the start. An action says what the mapping does and nothing of the other handlers: a resource server revokes tokens on `CaepSessionRevoked` whatever the event is mapped to. Entries add to the defaults. The event is named by its alias or URI; an alias is found whatever its case is, so `EASYSSF_RECEIVER_EVENTACTIONS_CAEPSESSIONREVOKED=ignore` works, and such an entry goes before one that writes the alias as it is. A key that is no event type fails the start. The actions for sessions do nothing where the application does not log users in. |
| `easyssf.receiver.oidc-client.session-event-types` | (none) | Deprecated, removed in 0.11.0: use `event-actions`. Events that terminate the session (or user sessions) of their subject; if set, it replaces the events mapped to `terminate-session`. An event that logs the user out, by `user-event-types` or by its default (`CaepCredentialChange`), keeps doing that, as in 0.9.0 an event of both lists did; only `event-actions` makes it end one session. |
| `easyssf.receiver.oidc-client.user-event-types` | (none) | Deprecated, removed in 0.11.0: use `event-actions`. Events that terminate all sessions of their subject's user; if set, it replaces the events mapped to `logout-user`. |
| `easyssf.receiver.oidc-client.scim-attribute-claims.*` | `externalId: sub`, `id: sub`, `userName: preferred_username` | Attributes of the `scim` subject of a SCIM Event and the claim of the logged-in user each is compared with. |

## Event types

Shared with a transmitter in the same application, which is why most of these are at `easyssf.*`.

| Property | Default | |
|---|---|---|
| `easyssf.event-aliases.<alias>` | (none) | Aliases for event type URIs, e.g. `AcmeLogin: https://events.acme.example/login`, usable wherever an event type is named. Not at `easyssf.receiver.*`, as they are the same for a transmitter of the application. |
| `easyssf.receiver.event-aliases.<alias>` | (none) | Deprecated since 0.10.0, use `easyssf.event-aliases`: where the aliases were before. Still registered, after the ones of `easyssf.event-aliases`. |
| `easyssf.event-families.<name>` | (none) | A family of event types of the application, or of a profile that is still a draft, by the name it is referred to with. `.namespace` is what the URIs of its event types start with, ending in `/` or `:`; `.event-types` are its event types, each by what follows the namespace (`workload-disabled`), which get an alias, the name of the family and their own in Pascal case (`WiseWorkloadDisabled`). The namespace alone may be given as the value of the family: `wise: https://schemas.openid.net/secevent/wise/event-type/` for the draft of OpenID WISE, whose namespace may still change. The family can then be named where `caep` or `risc` can: in `event-max-age`, and for all its event types in `events-requested`. A name or a namespace of another family, and an alias that is taken, stop the start. In code: `SsfEventFamily.register(name, namespace).registerEventTypes(...)`. |

## Metrics

See [Metrics](../easyssf-receiver-spring-boot-starter/README.md#metrics). The health indicator is switched off with `management.health.easyssf.enabled=false`.

| Property | Default | |
|---|---|---|
| `easyssf.receiver.metrics.enabled` | `true` | |
