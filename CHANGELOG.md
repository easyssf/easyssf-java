# Changelog

The notable changes of every release. The section of a version is the text of its
[GitHub release](https://github.com/easyssf/easyssf/releases). The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

### Security

- **MySQL and MariaDB can treat distinct event IDs as duplicates.** Default collations can match
  `order-A` and `order-a`, causing the receiver to acknowledge the second event without running
  its handlers. They can also apply a revocation to the wrong session. The JDBC stores now check
  identifier comparisons and Unicode storage at startup and refuse incompatible tables, on any
  database. The stores are now tested on MariaDB as well. Microsoft SQL Server ignores trailing
  spaces in every collation; the stores have tables for it now and keep identifiers there in a
  way that makes them count, see Added.
- URLs that the other side provides are no longer named in messages and logs. A transmitter may
  put a token into the URL of its poll endpoint, and that URL was written to the log and to
  whatever shows the last poll error, the health of the Spring Boot starter for instance.
  - The messages about a failed poll, a failed stream management request, a response that is too
    large or late, an endpoint that is refused and the JWK Set say what failed and not where:
    "Poll request failed with status 503". The line about the stream that is used has no delivery
    endpoint, and the health details of the starter have no `jwksUri` any more.
  - A URL from the configuration of the application, the issuer, the metadata locations derived
    from it and the token endpoint, is still named, without query, fragment and user information.
  - What somebody else says is not quoted. An exception of an HTTP client, a parser or a handler
    is named by its type where a message is stored or shown, as its message may quote the URL it
    called; Spring's `RestClient` does. That goes for the exceptions of the JDBC stores as well,
    which quote the database. Of an error response of the transmitter the error code is taken if
    it is one of RFC 8935, RFC 6749 or RFC 6750, or one of the transmitter of easyssf
    (`SsfDeliveryProtocol.knownErrorCode`), and not the
    description; the issuer a transmitter returns for a stream is not quoted either.
  - The poller names a SET it could not process, and an acknowledgement it could not record
    before stopping, with the type of the exception and logs no stack trace of it: a store of
    acknowledgements is asked under a key that may be the poll endpoint.
    The same goes for the lines about a poller, a stream registration or a transmitter that
    could not be stopped, a listener that failed on the registration of a stream and a claim of
    a SET that could not be renewed, and the push handler logs no stack trace of keys it could
    not retrieve.
  - The processor names a handler that failed with the type of its exception and logs no
    stack trace: what a handler throws may quote what it called. The exception is still the
    cause of the `SsfEventHandlingException`. That is so whatever the type is, as it is for
    what an `SsfHttpClient`, a store of acknowledgements or a listener of a stream registration
    throws: an exception of easyssf that an application made itself has the words of the
    application.
  - `SsfUris.reasonOf` shows the message of an exception of easyssf only if easyssf made it,
    which the first frame of its stack trace says; an `SsfHttpException` is shown wherever it
    was made, as that is what an integration says something with. The last error of a poll and
    the line the poller logs about it are what the poller says itself, a refused poll endpoint
    included, or a type. What an `SsfTransmitterTokenProvider` throws is said in its words only
    for the provider of easyssf, `ClientCredentialsSsfTransmitterTokenProvider` itself, and by
    its type for any other (`SsfTransmitterTokenProvider.reasonOf`); the stream management
    reports every failure of a provider as an `SsfStreamException` now.
  - `SsfStreamRequest.from` and `SsfStreamConfiguration.request()` read a push endpoint with
    user information as one that is not named, rather than failing: what a peer sent is read
    leniently.
  - The issuer of a transmitter, its endpoints and the push endpoint of a stream
    (`SsfStreamDelivery.push`, `easyssf.receiver.push.delivery-endpoint-url`,
    `SsfStreamRequest.Builder.delivery` for a delivery made with the constructor) are refused
    with user information (`https://user:password@host/`). An issuer names a transmitter, a push is
    authorized with the `authorization_header` of the stream and a poll with an access token:
    nothing of SSF needs a password in a URL, and RFC 9110, section 4.2.4 deprecates it.
  The Quarkus extension gets this with the library. An `SsfHttpClient` of its own can say what
  went wrong with an `SsfHttpException`, whose message is shown; any other exception is shown by
  its type.
- `SsfStreamConfiguration.satisfies` compares the `authorization_header` of a push delivery in
  constant time, as the push endpoint does with the header of a request. The receiver asks it
  whether the stream a transmitter returned is the one it wants, with the header it expects.
  Found in the JavaScript port.

### Breaking changes

- **The HTTP types are in `easyssf-core`.** `SsfHttpClient`, `SsfHttpRequest`, `SsfHttpResponse` and
  `JdkSsfHttpClient` moved from `org.easyssf.receiver.http` to `org.easyssf.core.http`, so that a
  transmitter can push with them without depending on the receiver. Nothing about them changed but
  the package: code that implements `SsfHttpClient` or builds a `JdkSsfHttpClient`, the Quarkus
  extension among it, changes its imports. No configuration property changed
  (`easyssf.receiver.http.*` stays). The thread that ends requests of `JdkSsfHttpClient` is named
  `easyssf-http-timeout` unless `JdkSsfHttpClient.setTimeoutThreadFactory` says otherwise, which
  the Spring Boot starter does with `SsfReceiverThreads.httpTimeout()`.
- `SsfJtiDedupStore.seenBefore`, deprecated since 0.3.0, is marked for removal and goes in a
  release after this one. `claim` tells a SET that was processed from one that is being handled:
  `!store.claim(eventToken).isNew()` is what `seenBefore` returns. The library never calls it.
- **Existing MySQL and MariaDB installations** need a migration that rebuilds the tables of the
  receiver, so that identifiers are compared exactly. With
  `easyssf.receiver.jdbc.initialize-schema=always` the receiver applies it on startup, as migration 2
  of its schema, which takes as long as the tables are large and fails on rows that are the same
  once compared exactly. Otherwise, and to choose the moment, run
  [`schema-mysql.sql`](easyssf-receiver-jdbc/src/main/resources/org/easyssf/receiver/jdbc/schema-mysql.sql)
  or
  [`schema-mariadb.sql`](easyssf-receiver-jdbc/src/main/resources/org/easyssf/receiver/jdbc/schema-mariadb.sql)
  with your table prefix before startup; the store that refuses a table names the statements for
  it. For a manual installation run the same script after `schema.sql`.
- **The schema of the receiver's JDBC stores has versions.** Where the receiver may change the
  tables (`initialize-schema` `embedded` or `always`) it creates a table `EASYSSF_SCHEMA_VERSION`
  (with your table prefix), creates all three tables of the stores, also the one of a store the
  application does not use, and applies numbered migrations: `V1__baseline.sql` is the schema of
  0.9.0 and `V2__exact_identifiers` the change above. Tables of an earlier release are brought to
  the baseline first. With `initialize-schema=never` nothing changes, unless the version table says
  the tables are behind: then the application stops. An installation with its own migration tool
  runs the numbered scripts from `V2` on; `V1` creates what it has.
- **Revocations from 0.9.0 and earlier** may no longer match if the issuer or ID was stored
  literally and contains U+0000 or exceeds 255 Java UTF-16 code units. Reapply affected
  revocations before accepting traffic. A disposable test installation can start with empty
  tables if losing revocations, pending acknowledgements and replay history is acceptable.
- **The access of the JDBC stores to a database is in `easyssf-core`.** `SsfJdbcOperations`,
  `SsfJdbcRowMapper`, `SsfJdbcException`, `SsfJdbcDuplicateKeyException` and
  `DataSourceSsfJdbcOperations` moved from `org.easyssf.receiver.jdbc` to `org.easyssf.core.jdbc`,
  where the stores of a transmitter use them as well. Code that implements `SsfJdbcOperations` or
  creates a `DataSourceSsfJdbcOperations` needs the new import; nothing else about them changed.
  `easyssf-core` names `java.sql` for that package alone (`requires static transitive`): an
  application that does not use it does not need the module.
- **What a receiver asks of a stream is a type of its own, `SsfStreamRequest`.** Until now
  `SsfStreamConfiguration` was both the request of a receiver and the answer of a transmitter.
  For code that manages streams:
  - `SsfStreamConfiguration.push(...)` and `poll(...)` are now `SsfStreamRequest.push(...)` and
    `poll(...)`, with the same arguments. `SsfStreamRegistrar.forManagedStream`,
    `SsfStreamClient.createStream` and `replaceStream` take a `SsfStreamRequest`.
  - `SsfStreamClient.updateStream(streamId, Map)` takes a `SsfStreamRequest` as well:
    `SsfStreamRequest.builder().description("...").build()` in place of `Map.of("description", "...")`.
  - `SsfStreamConfiguration.deliveryEndpointUrl()` returns `null` for an `endpoint_url` that is not
    a URI, where it threw before.

  Code written for 0.9.0 keeps compiling for one release: `SsfStreamConfiguration.push(...)` and
  `poll(...)`, `SsfStreamClient.createStream(SsfStreamConfiguration)`,
  `replaceStream(String, SsfStreamConfiguration)`, `updateStream(String, Map)` and
  `SsfStreamRegistrar.forManagedStream(..., SsfStreamConfiguration)` are there as deprecated
  methods that are marked for removal. The two of `SsfStreamClient` that take a
  `SsfStreamConfiguration` send all its members as they are, as until now, and so does the
  registrar when it creates the stream; when it updates one, it sends the `delivery` member as it
  is given.
  `SsfStreamConfiguration` is the record it was.

  A member a transmitter defines for itself, which went into the map of a
  `SsfStreamConfiguration` until now, is said with `SsfStreamRequest.builder().property(name, value)`
  or `request.withProperty(name, value)`, and an option of the delivery with
  `SsfStreamDelivery.withProperty(name, value)`. They are sent as they are with a create, an update
  and a replace; `additionalProperties()` returns them. What a peer sent is read without them.
  `SsfStreamConfiguration.satisfies` compares them, so the registrar updates a stream whose
  transmitter has another value, or returns none, for one that is asked for. A property whose
  value is `null` is one that is not there, of a stream and of a delivery alike: SSF gives JSON
  `null` no meaning, and `property(name, null)` takes a member out.

  The Quarkus extension is affected in its `SsfTransmitterFactory`.
- **The receiver plans of the conformance harness are in `easyssf-test-conformance-receiver`.**
  `easyssf-test-conformance` keeps what starts and drives the suite (`ConformanceSuite`,
  `ConformanceApiClient`, `ConformanceSettings`, `ConformanceModuleResult`, the TLS material) and no
  longer depends on `easyssf-receiver`. A project that extends `AbstractReceiverConformanceTest`
  depends on `easyssf-test-conformance-receiver` instead; the packages are unchanged. In the base
  module `ConformanceSettings.receiverPort()` is `systemUnderTestPort()` (the setting
  `cts.receiver.port` is still read, `cts.system-under-test.port` is its new name),
  `receiverPushUrl()` moved to `AbstractReceiverConformanceTest`, and `ConformanceSuite.httpClient()`
  is replaced by `ConformanceSuite.sslContext()`.

### Added

- `SsfDeliveryProtocol` groups the members it names by the message they belong to:
  `POLL_REQUEST_MEMBERS` and `POLL_RESPONSE_MEMBERS` (RFC 8936, sections 2.2 and 2.3) and
  `ERROR_MEMBERS` (RFC 8935, section 2.3). `ERROR_INVALID_STATE` is the code the receiver refuses
  a verification event with whose state it did not ask with; it is among the codes
  `knownErrorCode` takes, and `SsfSetVerificationException.INVALID_STATE` is the same value.
- **Families of event types can be registered.** `SsfEventFamily` names the event types of a
  specification, or of an application, by what their URIs begin with: `SSF`, `CAEP`, `RISC` and
  `SCIM` are its constants, and `SsfEventFamily.register(name, namespace)` adds one, which is then
  found like the others (`of(uri)`, `named(name)`, `SsfEventTypes.familyOf`) and named where a
  configuration names a family (`set-validation.event-max-age.<name>`). That is how the event types
  of a profile that is still a draft are named together, the Workload Identity Shared Events
  profile (OpenID WISE) for instance, whose namespace may still change and which easyssf therefore
  has no constant for: `SsfEventFamily.register("wise",
  "https://schemas.openid.net/secevent/wise/event-type/")`, with `SsfEventTypes.registerAlias` for
  the event types an application uses. A name or a namespace that another family has is refused,
  and a name is a family or an alias of an event type and never both, whatever its case: a family
  called `caepsessionrevoked` would otherwise take the age limit of `CaepSessionRevoked`.
  `SsfEventFamily` is a class and no enum, so it cannot be switched over.
  A family names its event types with `registerEventTypes("workload-disabled", ...)`, each by what
  follows the namespace in its URI. Each gets the alias the event types of the specifications
  have, the name of the family and its own in Pascal case (`WiseWorkloadDisabled`, see
  `aliasOf`), so no URI is written twice. And the name of a family stands for all its event types
  where several are listed: the event types a stream asks for (`SsfStreamRequest.builder()
  .eventsRequested("wise")`, `easyssf.receiver.stream.events-requested`) and, on the transmitter,
  the ones it supports and a receiver may get. `SsfEventTypes.resolveAll` does that; `caep` is
  every CAEP event type easyssf has a constant for. What a peer sends is not read that way.
  In the Spring Boot starter: `easyssf.event-families.<name>.namespace` and `.event-types`, or the
  namespace alone as `easyssf.event-families.<name>`, properties the Quarkus extension can mirror
  with `SsfSettings`. They are not at `easyssf.receiver.*`, as the families are kept once for an
  application and are the same for its receiver and its transmitter.
- `SsfGenericEvent.builder(eventType)` builds an event of a type easyssf has no model of, member
  by member, with a method for each of the members CAEP 1.0, section 2 has for all its events
  and other profiles take over: `eventTimestamp(Instant)`, which is written in seconds,
  `initiatingEntity`, and `reasonAdmin` and `reasonUser` by language. Until now such an event was
  a map an application filled.
- `SsfSettings` in `easyssf-core` is what an application settles once for all of easyssf in it, for
  its receiver and its transmitter alike: so far `eventFamilies` and `eventAliases`.
  `SsfSettings.builder()...build().apply()` registers the families, then the aliases, and an
  `SsfSettingsException` names the setting and the entry that was refused (`setting()`, `name()`,
  `value()`), so that an integration can say it with the name of its property. The Spring Boot
  starter maps `easyssf.event-families` and `easyssf.event-aliases` onto it; the Quarkus extension
  can do the same with its properties, and settings both sides share will be added here.
- `SsfSetPolicy` is what a receiver demands of a SET beyond what makes it a valid SET of its
  transmitter, by event type, event family or transmitter: `NimbusSsfSetVerifier.addPolicy` adds
  one, it is asked about every SET that is verified, and a SET it refuses is answered like one
  that is not valid, `getPolicies` and `removePolicy` say and change which they are, and
  `SsfSetVerifier.withPolicies` puts policies around a verifier of another kind. A policy refuses
  with one of the error codes of RFC 8935, section 2.4, for which `SsfSetVerificationException`
  now has `ACCESS_DENIED` and `AUTHENTICATION_FAILED` as well. `SsfSetMaxAgePolicy` is the one for the age of a SET (`iat`), for all events, by family,
  by what the URIs of the event types of an application start with, and by event type. Its
  builder reads the names a configuration has for them with `maxAgeOf(name, maxAge)`, which the
  Quarkus extension can use in place of its own parsing: an alias is found whatever its case is,
  and a name that is no event type, family or start of URIs is refused, so that a limit is never
  one for nothing; what URIs start with begins with a scheme, so `foo/` is refused as well, also by
  `maxAgeOfNamespace`. The
  starter makes it of `easyssf.receiver.set-validation.max-age` and
  `set-validation.event-max-age.<event or family>`, and gives it and the `SsfSetPolicy` beans of
  the application to the verifier each transmitter has in the end, also one the application
  supplies or a customizer puts in. Nothing is refused by default: RFC 8417 does not limit the
  age of a SET, and a transmitter delivers one again with the `iat` it had. Properties and a hook
  the Quarkus extension can mirror.
- `SsfSetPolicies.apply(verifier, policies)` does that for any integration: it gives the verifier
  a transmitter ends up with the policies of the configuration and of the application, a
  `NimbusSsfSetVerifier` itself, each policy it does not have yet, and any other verifier around
  it. No verifier loses a policy by it: one that another is put around keeps what it demands, as
  it may be used on its own, so a SET that passes through both is asked about twice. Two
  `SsfSetMaxAgePolicy` with the same limits are equal, which is how the policy of a configuration
  that is made a second time is not added a second time. The Quarkus extension can call it in
  place of its copy of the starter's code.
- `SsfEventTypes.resolveName` finds the event type a configuration names: a URI, an alias, or an
  alias in another case, as an environment variable has it, and `null` for a name that is no
  event type. The keys of `easyssf.receiver.event-actions` and of `set-validation.event-max-age`
  are read with it, so `EASYSSF_RECEIVER_EVENTACTIONS_CAEPSESSIONREVOKED=ignore` takes the
  default away, and a key of `event-actions` that is no event type fails the start.
  `SsfEventActionHandler.resolveActionNames` reads such a map of a configuration as a whole: the
  event types by URI, the names of the actions in lower case with hyphens, an entry in another
  case before one that writes the alias as it is, and an `UnknownEventTypeException` that names
  the entry for a key that is no event type. The Quarkus extension can call it in place of its
  copy.
- **The JDBC stores of the receiver have tables for Oracle Database and Microsoft SQL Server**,
  as the stores of the transmitter have, so that an application that is both keeps all of it in
  one database. The baseline migration has a variant for each (`V1__baseline.oracle.sql`,
  `V1__baseline.sqlserver.sql`), `schema-oracle.sql` and `schema-sqlserver.sql` are the schemas
  for an installation that creates its tables by hand, and `JdbcSsfSchema.createProcessedSetTable`
  and its two siblings take the name of the database. Until now the receiver failed on Oracle
  Database with the first table (`ORA-00902: invalid datatype`), reported as a migration that
  broke, and refused its tables on SQL Server. On SQL Server an identifier is kept with `|`
  behind it, which the stores add and take off: it is what makes two identifiers that differ in
  trailing spaces two. Both are tested on a database somebody started
  (`-Pexternal-database-tests`) and by no build and no CI job, as running them takes accepting a
  license. The Quarkus extension needs nothing for it but the drivers.
- A database that is compatible with another and whose JDBC driver reports a name of its own can
  be taken for that other one. `SsfJdbcDatabase` in `easyssf-core` names the databases the stores
  have tables and statements for (`H2`, `POSTGRESQL`, `MYSQL`, `MARIADB`, `ORACLE`, `SQLSERVER`),
  each with the name its driver reports, and `SsfJdbcOperations.withDatabase(database)` returns
  operations that answer with that name, by which the stores choose. In the Spring Boot starter:
  `easyssf.receiver.jdbc.database`, `postgresql` for a database that speaks its SQL for instance,
  or `mariadb` for a MariaDB server behind the driver of MySQL. The Quarkus extension can offer
  the same with a property of its own.
- `SsfJdbcMigrator` in `easyssf-core` (`org.easyssf.core.jdbc`) applies numbered schema migrations
  through `SsfJdbcOperations` and notes them in a version table, by component (`receiver`,
  `transmitter`, `common`): each once, in order, with one of several nodes that start together
  doing the work. `JdbcSsfSchema.migrate(jdbc, tablePrefix)` applies the ones of the receiver,
  `JdbcSsfSchema.mismatch` says whether the tables are behind, and `JdbcSsfSchema.migrations` lists
  them; the Quarkus extension calls `migrate` where it creates the tables today.
- `easyssf-receiver-jdbc` tells a GraalVM native image of its SQL scripts
  (`META-INF/native-image/org.easyssf/easyssf-receiver-jdbc/resource-config.json`): `JdbcSsfSchema`
  reads the migrations as resources, which a native image has only if it is told. The Quarkus
  extension and Spring AOT need no resource hint of their own for them.
- `SsfJdbcScripts` in `easyssf-core` reads such migrations from scripts that are named as Flyway
  names them (`V2__what_it_does.sql`, `V2__what_it_does.mysql.sql` for one database), which is
  where the receiver has its own from, and `SsfJdbcKeys` makes the key of a row from what it is
  looked up by, as a SHA-256 in hex that compares the same under every collation.
- `SsfDeliveryProtocol` in `easyssf-core` holds the names of the delivery methods as constants: the
  media type and the `typ` of a SET, the members of a poll request and response (RFC 8936), the
  members of an error and the error codes (RFC 8935), named `ERROR_INVALID_REQUEST` and so on. The
  receiver, the transmitter and
  `TestTransmitter` write them from there; the constants that existed
  (`SsfSetVerificationException.INVALID_REQUEST` and the others, `SECEVENT_JWT_TYPE`) stay and
  have the same values.
- On `SsfEventTypes`, `familyOf(aliasOrUri)`, `eventTypes(family)` and `eventTypes()`, the event
  types a stream can deliver, in the order of their specifications.
- **Builders for events**, for code that publishes them: `SsfCaepEvent.builder(eventType)`,
  `SsfRiscEvent.builder(eventType)` and `SsfScimEvent.builder(eventType, subject)` have a method
  for each claim the record reads, under the same name, and `member(name, value)` for any other.
  They refuse an event type of another family, where `of(...)` answers `null`.
  `SsfEventTimestamps.toSeconds(Instant)` writes an `event_timestamp`.
- `SsfTransmitterMetadata.builder(issuer)` writes the metadata of a transmitter: a method for each
  member of SSF 1.0, section 7.1, and `claim(name, value)` for any other.
- **Naming a subject and reading back what was written**, in `easyssf-core`, for code that
  produces what a receiver reads: `SsfSubject.issSub(...)`, `email(...)`, `opaque(...)` and the
  others, each the subject of the identifier `SsfSubjectIdentifiers` makes;
  `SsfTransmitterMetadata.parse(Map)` and the lenient `from(Map)`; `SsfStreamStatus.from(Map)` and
  `claims()`. The receiver reads the metadata and the status of a stream with them.
- `SsfEventToken.parse(Map)` reads a SET from its claims: `iat` from the NumericDate, `aud` from a
  string or an array. It refuses claims without `iss`, `jti`, `iat` or an event and verifies
  nothing. `NimbusSsfSetVerifier` and the transmitter build their tokens with it, so the components
  of a token cannot differ from its claims.
- `SsfStreamState`, the three values of a stream status in SSF 1.0, section 8.1.2, and on
  `SsfStreamStatus` the accessors `state()`, `isEnabled()`, `isPaused()` and `isDisabled()`.
  `status()` stays text, so that a status that is none of the three can still be read; `state()` is
  `null` for it.
- **A minimal transmitter, not published.** The module
  [`easyssf-transmitter`](easyssf-transmitter) is a proof of concept for
  [#55](https://github.com/easyssf/easyssf-java/issues/55): transmitter metadata, stream management,
  verification, and poll and push delivery of signed SETs, everything in memory. It exists to use
  the types of `easyssf-core` from the producing side before 1.0 and passes the transmitter plans
  of the OpenID conformance suite. It is built with the project and not released to Maven Central;
  nothing published changes.
- **A Spring Boot starter for that transmitter, not published either.**
  [`easyssf-transmitter-spring-boot-starter`](easyssf-transmitter-spring-boot-starter) makes a
  Spring Boot application a transmitter with `easyssf.transmitter.issuer` and a receiver under
  `easyssf.transmitter.receivers.*`: the endpoints are served with Spring MVC, let through by
  Spring Security, and events are published through the `SsfTransmitter` bean. It passes the
  transmitter plans of the conformance suite as well
  ([`easyssf-transmitter-spring-boot-conformance-tests`](easyssf-transmitter-spring-boot-conformance-tests)).
  In an application that is a Spring Authorization Server its clients are the receivers and its
  key signs the SETs;
  [`easyssf-transmitter-spring-boot-examples`](easyssf-transmitter-spring-boot-examples) has such an
  authorization server and an OAuth 2.0 client that ends its sessions on its events, and an
  application with a transmitter for each of its tenants, which come and go while it runs.
  Receivers have read or manage access after the scopes `ssf.read` and `ssf.manage` of the CAEP
  Interoperability Profile, and access tokens bound to a client certificate (RFC 8705) or to a
  key (DPoP, RFC 9449) are accepted from their holder only.
  A receiver can be registered with what it may have: its events and delivery methods, where it
  may be pushed to, and the legacy profile `SSE_CAEP` for receivers of the drafts.
  A receiver can also be a client of another authorization server than the application, named by
  issuer and client or by a Spring Security client registration.
  SETs are delivered through an outbox: a failed push is tried again with a backoff, a receiver
  that answers `Retry-After` is waited for, and a SET that cannot be delivered is given up and
  kept for a while. [`easyssf-transmitter-jdbc`](easyssf-transmitter-jdbc), not published, keeps
  the outbox, the streams and their subjects in PostgreSQL, MySQL, MariaDB, Oracle Database or
  Microsoft SQL Server, so that a transmitter
  survives a restart, runs on several instances, and queues an event in the transaction of what
  caused it; the starter uses it when the application has a `JdbcTemplate`. Several instances
  deliver in turns, or at the same time with `easyssf.transmitter.outbox.parallel`. The transmitter
  is measured with Micrometer (`easyssf.transmitter.*`) and has a health indicator.
  [`example-transmitter`](easyssf-transmitter-spring-boot-examples/example-transmitter) is an
  application that is a transmitter and nothing else, and
  [`example-relay`](easyssf-transmitter-spring-boot-examples/example-relay) one that is a receiver
  of its identity provider and a transmitter for the services behind it.
  The application pauses, disables and deletes streams itself and the receiver is told with a
  stream updated event; the outbox is there for operators, in code and as an Actuator endpoint;
  a SET published in a transaction is pushed right after its commit; and the signing key can be
  changed while SETs signed with the key before are still on their way.
  A receiver may ask for a verification once a minute (`min_verification_interval`, 429 with
  `Retry-After` otherwise), and a transmitter can give a receiver a stream that is pushed to and
  one it polls, with different event types (`easyssf.transmitter.stream-per-delivery-method`); an
  event type moves from one of the two to the other when the receiver asks the other for it. A
  receiver can have a verification interval of its own, and refused verification requests are
  counted. A stream whose receiver stays away for `easyssf.transmitter.inactivity-timeout` is
  paused, disabled or deleted (`inactivity_timeout`, SSF 1.0, section 8.1.1). An `SsfSubjectMapper`
  says what a subject of the application is for a receiver, which is where pairwise subject
  identifiers go, and an `SsfEventMapper` does the same for subjects inside the payload of an
  event; both are told the client the receiver is, so that an identity provider gives it the
  `sub` of its ID tokens. An event that is published under an idempotency key is the same SET
  with the same `jti` however often it is published. A transmitter pushes over https only, also one
  on the machine of a developer: the `http` URLs it pushes to are named with
  `easyssf.transmitter.insecure-push-endpoint-urls`, `http://*` for any, for development. The threads a transmitter starts come from
  `SsfTransmitterThreads`, and every SQL statement of the JDBC stores is a method of
  `SsfTransmitterJdbcStatements` that an installation can override; a `SsfJdbcDialect` hands out its
  statements.
- `SsfReceiverThreads` in `easyssf-receiver` (`org.easyssf.receiver.thread`) says where the threads
  come from that a receiver starts, a method for each: the poller, the stream registrar, the
  renewal of claims, the HTTP timeout and the cleanup of the JDBC stores. The parts take the
  factories with `SsfStreamRegistrar.setThreadFactory`, `SsfSetProcessor.setClaimRenewalThreadFactory`,
  `JdkSsfHttpClient.setTimeoutThreadFactory` and `JdbcSsfStoreCleanup.setThreadFactory`, next to
  `SsfPoller.setThreadFactory` that was there. The threads are what they were, but for their names,
  which all start with `easyssf-receiver-` now (`ssf-poller` is `easyssf-receiver-poller`): a
  dashboard or an alert that goes by thread names needs the new ones. The
  Spring Boot starter takes a `SsfReceiverThreads` bean; the Quarkus extension can hand the
  factories of its container to the same setters.
- `SsfReceiverJdbcStatements` in `easyssf-receiver-jdbc` has a method for every SQL statement of
  the JDBC stores, 17 of them, with the statement the stores ran as its default. The stores take
  it in a constructor next to the ones with a table prefix, and the Spring Boot starter takes a
  bean; an installation overrides the method of the statement it needs changed. The Quarkus
  extension can offer the same through the new constructors.
- `easyssf.receiver.oauth2.client-registration` in the Spring Boot starter names a client
  registration of Spring Security, and the receiver takes its token endpoint, client id and client
  secret from it: an application that logs users in as the client that manages its stream no longer
  repeats the three. Properties that are set besides win, and the scopes stay the receiver's own.
  Also per transmitter, `easyssf.receiver.transmitters.<name>.oauth2.client-registration`.
- `easyssf.receiver.event-actions` maps an event type to what it does. To the local sessions of an
  application that logs users in (`oidc-client`): `terminate-session`, `logout-user` or
  `require-authentication`. In any application, one that is a resource server only as
  well: `log` (`SsfLoggingEventAction` in `easyssf-receiver`), `ignore`, or the name of an action
  of the application, a `SsfEventAction` bean. An action for sessions is not applied where there
  are none; the starter warns of such an entry at the start, unless it is one of the two
  defaults. Other handlers see the event whatever it is mapped to.
  `require-authentication` takes the login out of a session and keeps the session
  (`SsfSessionTerminator.requireAuthentication`, which ends the session for a terminator that does
  not override it). A session whose user had to log in again goes on for that user only: for
  another user who logs in to it, what it held is removed. The same user is the same `sub` from
  the same issuer through the same client registration, as the ID token has them; the name of the
  login is not compared, and after a login without an ID token nothing is kept. The action does not yet make the
  identity provider ask the user again. It replaces the two lists
  `session-event-types` and `user-event-types`, which are deprecated, still work, and are removed in
  0.11.0: a list that is
  set replaces the events mapped to its action. An event type of `session-event-types` that logs
  the user out, by `user-event-types` or by its default, keeps doing that, as an event of both
  lists ended all sessions of the user until now; `event-actions` is what makes it end one session.
  An event that logs the user out and names a session ends that session by itself, and then the
  sessions of the user if it names one (`SsfSessionTerminationEventHandler`): until now the session
  stayed open where the event named no user, or where the receiver did not find the user in it.
  A `SsfSessionTerminator` is called twice for such an event. In `easyssf-receiver`, `SsfEventAction` and
  `SsfEventActionHandler` (`org.easyssf.receiver.event`) apply an action to the events of the types
  it is mapped to, and `SsfSessionTerminationEventHandler` has a builder, with the event types that
  ask for a new login and those that are only logged; the Quarkus extension can offer the same
  mapping.
- `SsfTypeUtil` in `org.easyssf.core.support` reads members of parsed JSON leniently: a string, a
  URI, the strings of an array, an object as a map. The value objects of `easyssf-core` use it in
  place of private helpers of their own.
- `SsfVersion` in `easyssf-core` names the versions of the specification, `SSF_1_0` and the
  implementer's drafts `1_0-ID1` to `1_0-ID3`, and `SsfTransmitterMetadata.version()` reads the
  `spec_version` of a transmitter as one of them: the first draft if it names none (SSF 1.0,
  section 7.1), `null` for a version easyssf does not know.
  `SsfTransmitterMetadata.SPEC_VERSION_1_0` is deprecated in its favour.
- `SsfStreamRequest`, `SsfStreamDelivery` and a builder for `SsfStreamConfiguration` in
  `easyssf-core`, for both sides of the stream management API (SSF 1.0, section 8.1.1): a receiver
  builds a request, a transmitter reads one strictly with `SsfStreamRequest.parse`, which names the
  member it refuses, and completes it to a configuration with `SsfStreamConfiguration.builder`.
  `SsfStreamConfiguration` gained `delivery()`, `request()`, `minVerificationInterval()`,
  `inactivityTimeout()` and `satisfies(request)`. The `Authorization` header of a push delivery is
  left out of `toString()`.
- `JdbcSsfSchema.comparesIdentifiersExactly` and `requireExactIdentifiers` check a store's table.
  `exactIdentifierStatements` supplies MySQL and MariaDB migration SQL for custom table prefixes.
  The new default method `SsfJdbcOperations.databaseProductName()` returns `null`. Both built-in
  adapters supply the product name so new tables use the appropriate settings.

- `private_key_jwt` for an authorization server that finds the key of the client by its certificate,
  Microsoft Entra ID for instance: with
  `ClientCredentialsSsfTransmitterTokenProvider.setClientAssertionCertificate(X509Certificate)` the
  client assertion names the certificate in its `x5t#S256` header, the SHA-256 thumbprint of its DER
  encoding (RFC 7515, section 4.1.8), next to the `kid` if one is set. A certificate that is not the
  one of the private key is refused. In the Spring Boot starter:
  `easyssf.receiver.oauth2.private-key-jwt.certificate`, the certificate in PEM format as a location
  or as content; with `algorithm=PS256` that is what Entra documents for its certificate credentials.
  Entra looks for the thumbprint and not for a `kid`, so `private-key-jwt` could not work there
  before. Not yet tried against an Entra tenant. The Quarkus extension can mirror the property.
- `TestTransmitter.requirePrivateKeyJwt(X509Certificate...)` authenticates a client like such a
  server: the assertion has to name one of the certificates in `x5t#S256` and to be signed with its
  key, a `kid` does not find a certificate. `TestTlsIdentity.privateKey()` returns the key of the
  certificate of a test identity to sign with. `requirePrivateKeyJwt()` without arguments, which
  would be ambiguous between the two, is a method of its own and knows no key of the client, as it
  did before.
- `SsfUnicode` in `easyssf-core` tells whether text is Unicode, without a surrogate that has no
  pair, and escapes such surrogates in a JSON document, see Fixed. `TestTransmitter.signSet(String)`
  signs the claims of a SET given as JSON text as they are, for a SET no JSON writer produces.
- `SsfEvent` in `easyssf-core` is what the events of all families have in common: type, alias and
  payload. `SsfCaepEvent`, `SsfRiscEvent` and `SsfScimEvent` implement it, and there are two new
  ones: `SsfStreamEvent` (`org.easyssf.core.stream`) for the verification and the stream
  updated event, and `SsfGenericEvent` for event types easyssf has no model of.
  `SsfEvent.initiator()` gives the `initiating_entity` of an event as `SsfInitiatingEntity`;
  `SsfCaepEvent.initiatingEntity()` still returns the text, also one CAEP does not define.
- `SsfEventContext.events()` gives the events of a SET as the types of their families, and
  `events(SsfCaepEvent.class)` those of one; `SsfEventHandler.forEvents(type, handler)` makes a
  handler that is called for each event of a type (`SsfTypedEventHandler`). The handlers of the
  receiver for CAEP, RISC and SCIM events and the validation of verification events read the
  events that way now; they behave as before.
- `SsfProfile` in `easyssf-core` names the version of the protocol two sides speak: `SSF_1_0`,
  and `SSE_CAEP` for the drafts before it, which Apple Business Manager still uses.
  `SsfDeliveryMethod.legacyUri()` and `fromUri` know the names the drafts had for push and poll,
  and `SsfStreamDelivery.isPush()`, `isPoll()` and `deliveryMethod()` recognise them: a stream
  configuration with a legacy name was neither push nor poll before.
- `SsfUris.isLoopback` in `easyssf-core`: the loopback check of `SsfTransmitterUriPolicy`, which
  still has it, for the transmitter as well. A transmitter may have an `http` issuer on a loopback
  address, as a receiver already accepts one.

- Spring Boot starter: a `JwtDecoder` bean of the application that was not given the
  `SsfRevokedTokenValidator` is warned about at startup. Spring Boot gives the validator to the
  decoder it configures only, and a decoder of the application without it accepts the access tokens
  of a revoked session or user until they expire. The check goes by what the bean was created
  with.

### Changed

- Where an application lists event types, the event types a stream asks for
  (`SsfStreamRequest`, `easyssf.receiver.stream.events-requested`), a name that is no event type is
  refused: not an absolute URI, no alias and not the name of an event family. It was passed on as
  it is, so a misspelled alias was requested of the transmitter as an event type that is no URI.
  `SsfEventTypes.resolveAll` throws an `IllegalArgumentException` that names it; an alias is found
  in any case. What a transmitter sends is not read that way. For the same reason an alias is
  registered for an absolute URI only (`SsfEventTypes.registerAlias`, `easyssf.event-aliases`):
  a text with a colon that is no URI was taken, and the alias then stood for it in such a list. The Quarkus extension gets this with
  the library: an application with such a name in its configuration no longer starts.
- Spring Boot starter: the aliases of event types are configured at `easyssf.event-aliases.<alias>`,
  next to `easyssf.event-families` and no longer below `easyssf.receiver`. `SsfEventTypes` keeps
  aliases once for an application, so the ones of a receiver were the ones of a transmitter in the
  same application already, and one property now says so for both.
  `easyssf.receiver.event-aliases` is deprecated, still works, and is removed in 0.11.0; an alias
  may be at both with the same URI. The Quarkus extension can keep its property where it is, as it
  has no transmitter.
- The client assertion of `private_key_jwt` has the `typ` header `JWT` and the claim `nbf`, the time
  it was issued at. Both are optional in RFC 7523 and listed by Microsoft Entra ID. An authorization
  server that validates `nbf` and whose clock is behind the receiver's by more than it tolerates
  refuses the assertion as not yet valid, where it took it before.
- A SET that holds text that is not Unicode, an escaped surrogate without its pair such as
  `"\uD800"` (RFC 8259, section 8.2), in its header or anywhere in its claims, is rejected as
  `invalid_request` by `NimbusSsfSetVerifier`, see Fixed. It was accepted before unless the text
  was in a claim the verifier compares, the issuer for instance.
- A SET whose `jti` holds the character U+0000 is rejected as `invalid_request` by
  `NimbusSsfSetVerifier`, see Fixed. It is Unicode and JSON writes it as `\u0000` (RFC 8259,
  section 7), so this is a limit of the receiver like the 255 characters of a `jti`, not a rule of
  a specification.
- A SET with an event whose name in `events` is empty or blank is rejected as `invalid_request` by
  `NimbusSsfSetVerifier` (RFC 8417, section 2.2: the name of an event is a URI). It was accepted
  before, and the event without a type was handed to the handlers next to the real ones.
- The Keycloak of the examples is 26.8.4 (was 26.8.2-3).

### Fixed

- An HTTP client that fails with an exception that is not checked no longer has a SET refused.
  The receiver took only an `IOException` for a call that failed. With a client that throws a
  `RuntimeException` while the keys of the transmitter cannot be retrieved, a push first failed
  with that exception and was then answered with 400 `invalid_key`, which a transmitter takes
  for final. The library calls the new `SsfHttpClient.send` now, a default method that hands an
  unchecked exception of `execute` on as an `SsfHttpException` naming its type; the keys, the
  metadata, the token endpoint, the stream management and the poll go through it. The Quarkus
  extension gets this with the library and has nothing to change.
- A SET that is verified with a key the receiver has kept no longer ends an outage of the JWK
  Set. While the keys of a transmitter that has changed its key could not be read, a SET of the
  old key in between made the receiver refuse the next SET of the new key with 400
  `invalid_key`. Whether the keys can be had is noted where they are read now.
- `JdbcSsfTokenRevocationStore` kept the older of two revocations of the same session or subject
  that two instances recorded at the same moment: the instance with the more recent time found no
  row, the other one wrote its row, and the first then took that row for a more recent
  revocation and left it. A token issued between the two times was not rejected. The store now
  asks for a more recent row where it means one, and goes through update and insert again when
  another instance got in between, ten times at most. A revocation is also never kept for less
  long than it was: an instance that began earlier could shorten what a later one had written. And
  a revocation that changes nothing is taken for recorded with a driver that counts the rows that
  changed and not the ones that matched (MySQL Connector/J with `useAffectedRows`), where it had
  looked like no row.
- `SsfEventHandler.forEvents` refuses a type the receiver makes no events of, a class of the
  application that implements `SsfEvent` for instance: its handler was accepted and never called.
- A SET whose ECDSA algorithm does not go with the curve of its key (RFC 7518, section 3.4), ES512
  with a key of the curve P-384 for instance, is refused with `invalid_key` and no longer with
  `invalid_request`: the key is no key for that SET, which is what RFC 8935, section 2.4 has the
  code for.
- A poller that stops does not send its pending acknowledgements while the transmitter asked it
  to wait with `Retry-After`; they stay pending, as after any flush that does not get through.
- `JdbcSsfSchema.comparesIdentifiersExactly` took a collation that folds the case of ASCII letters
  only for an exact one: its probe in upper case had its accented letter in upper case as well,
  which such a collation tells apart. The probe is compared with two more texts. None of the
  databases the stores are tested on has such a collation by default.
- `SsfJdbcKeys.ofText` gave two texts that differ only in a surrogate without its pair the same
  key, as each of them was written as `?`. Keys of text that is Unicode are what they were.
- The JDBC stores for processed SETs and for poll acknowledgements refuse an issuer, or a poll
  endpoint a poller is known by, of more than 255 characters with a message that says so and does
  not quote it. The column keeps 255: the database refused the row with an error of its own, or
  kept the start of it only where it is not strict about that. Such a transmitter cannot use these
  stores. A character outside of the Basic Multilingual Plane counts as one on PostgreSQL, MySQL,
  MariaDB and Oracle Database, as they count it, and as two on any other database.
  `SsfJtiDedupStore.requireStorableIssuer` and `SsfPollAckStore.requireStorableIssuer`, which do
  nothing unless a store overrides them, let an integration ask when it starts: the Spring Boot
  starter does for the issuer of every transmitter and fails the start, and the Quarkus extension
  can do the same without knowing which stores it has. `JdbcSsfSchema.requireStorableIssuer` is
  the check itself.
- A polled SET whose `jti` is longer than 255 characters was delivered again for good with the
  database stores: the SET is rejected, but the report of the rejection could not be kept in the
  acknowledgement table, whose column for the `jti` has that length, so the transmitter was never
  told. The same held for a SET listed under another key than its `jti`, which is reported under
  that key, as long as the transmitter likes. The poller now keeps such a report in memory until a
  request carried it, whatever the acknowledgement store, for at most 100 SETs and a `jti` of up to
  8192 characters; these reports count for `maxAckBatch` like the others, go first, and are sent by
  the flush on stop. A SET beyond those bounds is not reported and not settled: it is logged with a
  warning, and a long poll waits the interval before it asks for it again. Log messages and error
  descriptions show the first 64 characters of such a `jti`.
- A SET whose `jti` is not Unicode, an escaped surrogate without its pair, was accepted, and
  handled when pushed. Polled it could never be acknowledged: the `jti` went back to the transmitter
  as `?`, as it cannot be encoded as UTF-8, and the SET came again with every poll. Such a SET is
  rejected now, see Changed, and the poller reports it under the `jti` it came with, escaped in the
  request, and keeps the report in memory like the one of a `jti` that is too long.
- A SET whose `jti` holds U+0000 was delivered again for good with the stores on PostgreSQL, which
  keeps that character in no text column: the SET could not be recorded as processed, so it was
  never acknowledged. It is rejected now, see Changed, and the poller keeps the report in memory
  like the one of a `jti` that is too long.
- `JdbcSsfTokenRevocationStore` failed on the id of a session or a subject longer than 255
  characters, the length of its column, and on PostgreSQL on one with U+0000: the revocation did
  not take effect, the handler failed and the SET was delivered again for good. Such an id, and
  such an issuer, is now kept as its SHA-256 and revoked like any other. The column `KIND` says
  what a row keeps that way (`SESSION/ID`, `SESSION/ISS`, `SESSION/ISS+ID`, the same for `SUBJECT`),
  so a literal ID can never match the encoded value of another ID. See Breaking changes above.
- A polled SET listed under another key than its `jti` was delivered again for good with the
  stores on PostgreSQL if that `jti` holds U+0000: the report of the rejection quotes the `jti` in
  its description, which the acknowledgement table could not keep. The poller now replaces U+0000
  and surrogates without their pair by U+FFFD in the description of every report, and so does
  `JdbcSsfPollAckStore`, which could also cut a description of more than 1024 characters in the
  middle of a surrogate pair. The store also checks that the description column can hold
  Unicode when it starts.
- The reports the poller keeps in memory, see above, were sent to whatever endpoint it polled next.
  A poller without `setTransmitter` whose endpoint changed, as a stream that was created anew at
  another transmitter does it, reported the SETs of the first endpoint to the second. They are now
  kept under the key the acknowledgement store uses, the transmitter or the endpoint, and wait for
  it. The bound of 100 holds for all keys together: when it is reached, a report for the endpoint
  polled now takes the place of the oldest one that waits for another. The Spring Boot starter
  sets the transmitter and was not affected.
- `InMemorySsfJtiDedupStore` kept a SET under `SsfEventToken.idempotencyKey()`, the issuer and the
  `jti` joined with `::`, which is the same text for the issuer `https://a` with the `jti` `b::c`
  and the issuer `https://a::b` with the `jti` `c`: with both as transmitters of one receiver the
  second SET was skipped as a duplicate. The store keeps the two apart now, as the JDBC store does.
  The key itself is unchanged, its javadoc says what it cannot tell apart; a handler that takes
  SETs of several transmitters whose issuers it does not choose keys by `iss()` and `jti()`.
- A poll whose response held only SETs that could not be handled asked for more all the same when
  the transmitter said that there was more, up to 100 requests in a row that each returned the same
  SETs. A poll now goes on fetching only after a response of which a SET was acknowledged or
  reported.

## [0.9.0] - 2026-12-20

A release for receivers with several transmitters, and for authorization servers that
take no client secret. The events of a transmitter only take effect on the sessions and
access tokens of the issuers it is responsible for: **a transmitter that is not the
issuer of the tokens and sessions has to be given that issuer with `subject-issuers`,
its events are ignored otherwise.** Every transmitter can have a push endpoint of its
own, and an OIDC client with Spring Session has its sessions terminated in the session
store, for all its instances. The receiver authenticates at the token endpoint with
`private_key_jwt`, with a client assertion of its platform or with its TLS client
certificate. SETs may be signed with more algorithms than `RS256` by default, a poll
response has to be one (RFC 8936, section 2.3), and the starter is built against Spring
Boot 4.2. Five code reviews of the receiver are behind most of Fixed: stopping, timeouts
and acknowledgements of the poller, verification requests that were never answered, and
an `Authorization` header that could reach the log. The Quarkus extension mirrors
`subject-issuers`, the three client authentication methods, the push endpoint per
transmitter and `poll.allow-empty-response` when it adopts this release.

### Security

- The events of a transmitter only take effect on the sessions and access tokens of the issuers it
  is responsible for: its own, the `iss` of its SETs, and the ones the receiver is told besides
  (#89). The signature of a SET proves who sent it, not that the sender is responsible for the
  subject, and before a transmitter was trusted for every subject it named. Where an application has
  several transmitters, the identity providers of its tenants for instance, the one of a tenant
  could end the sessions and revoke the tokens of the users of another: with an `iss_sub` identifier
  that names the other issuer, or with an identifier that names none (`email`, `phone_number`,
  `opaque`, `scim`, a session without issuer), which matched the sessions of the users of every
  issuer.
  - `SsfSessionTerminationEventHandler` and `SsfTokenRevocationEventHandler` ignore an event whose
    subject names an issuer the transmitter is not responsible for, with a warning.
  - Subjects that name no issuer are matched within the issuers of the transmitter: only sessions
    whose `iss` claim is one of them are terminated.
  - **Changed behaviour:** a transmitter that is not the issuer of the tokens and sessions, an SSF
    service next to the identity provider for instance, has to be given that issuer:
    `easyssf.receiver.subject-issuers` (`easyssf.receiver.transmitters.<name>.subject-issuers`),
    `SsfTransmitter.Builder.subjectIssuers` or `SsfSetProcessor.setSubjectIssuers`. Its events
    were applied without before and are ignored otherwise. A session of a login that does not tell
    its issuer, without an `iss` claim, is no longer matched by the `SsfSessionMatcher` of the
    Spring Boot starter.
  - New API, all additions: `SsfEventContext.subjectIssuers()` and a constructor that takes the
    further issuers, `SsfSetProcessor.setSubjectIssuers`, `SsfTransmitter.getSubjectIssuers()`,
    `SsfTransmitters.subjectIssuers(issuer)`, the default method
    `SsfSessionTerminator.terminateSessions(SsfSubject, Set<String>)`, which
    `SsfSessionTerminationEventHandler` calls now, `SsfSubjectClaimsMatcher.matches` with the
    issuers, and in the Spring Boot starter the default method
    `SsfSessionMatcher.matches(subject, authentication, issuers)`.
  - For the Quarkus extension: a `SsfSessionTerminator` of one's own that implements only
    `terminateSessions(SsfSubject)` keeps working and is protected against subjects that name
    another issuer, but still matches subjects without issuer across issuers; it should implement
    the new method and pass the issuers to `SsfSubjectClaimsMatcher.matches`. The property
    `subject-issuers` has a counterpart to mirror, wired to `SsfSetProcessor.setSubjectIssuers`.

### Changed

- `HttpSessionSsfSessionTerminator` of the Spring Boot starter no longer goes through all sessions
  for every event (#94). It indexes the sessions by the `sid` and the `sub` of their user, so an event
  whose subject names a session or a user by `iss_sub` or an opaque identifier looks at the sessions
  with that identifier only: about a microsecond per event whatever the number of sessions, where
  100,000 sessions took 28 ms per event, and a burst of events that long for each of them. Which
  sessions an event terminates is unchanged, the `SsfSessionMatcher` decides as before. Subjects
  that name the user in another way (`email`, `phone_number`, `scim`, `aliases`) are compared with
  every session as before, and so is every subject when the application provides a
  `SsfSessionMatcher` of its own. The terminator is a `HttpSessionAttributeListener` now, by which
  it follows the security context of a session; Spring Boot registers it as before. An application
  that changes the authentication inside the stored security context without storing the context
  again, which Spring Security does not do, has that session terminated for the new user only after
  the terminator looked at all sessions again, at most a minute later.

- The default of the JWS algorithms accepted for SETs is `RS256`, `RS384`, `RS512`, `PS256`, `PS384`,
  `PS512`, `ES384` and `ES512` (was `RS256` only): the CAEP Interoperability Profile no longer asks
  for `RS256` and 2048-bit keys, so a transmitter may sign with another algorithm. The keys still
  come from the JWK Set of the transmitter only. The default is the new constant
  `NimbusSsfSetVerifier.DEFAULT_ACCEPTED_ALGORITHMS`, which the Quarkus extension can use for the
  default of its property. Set `easyssf.receiver.set-validation.accepted-algorithms=RS256`
  (`NimbusSsfSetVerifier.setAcceptedAlgorithms`) for the former behaviour. The minimum RSA key size
  stays at 2048 bits.
- Algorithms on 256-bit elliptic curves, which draft-jones-jose-update-alg-recommendations
  deprecates for JOSE, are logged with a warning where they are used: `ES256`, `ES256K`, `EdDSA` or
  `Ed25519` in the accepted algorithms for SETs, which still have to be configured, and a client
  assertion (`private_key_jwt`) signed with a key of the curve P-256.
- The Spring Boot starter is built and tested against Spring Boot 4.2.0 (was 4.1.3), and with it
  against Spring Security 7.2 (was 7.1) and Spring Framework 7.1. The code, the properties and the
  auto-configuration of the starter are unchanged; an application on Spring Boot 4.1 is no longer
  covered by the tests.

- A stream the receiver manages with PUSH delivery and an `Authorization` header
  (`easyssf.receiver.push.expected-auth-header`) is updated at the transmitter on every start, unless
  the transmitter returns that very header in the stream configuration, see Fixed. Transmitters keep
  the header to themselves as a rule, so expect one `PATCH` of the stream per start where the stream
  was only looked up before.
- The message of an `SsfStreamException` for a call the transmitter refused no longer ends with the
  response body as it is, only with the error code and description of an error document (`err`,
  `error`, `description`, `error_description`), see Fixed.
- A `401` from the stream management or poll endpoint is answered with a second request only when
  `SsfTransmitterTokenProvider.getAccessToken()` returns another token after `invalidate()`. A
  configured access token was sent twice before, to be refused twice.

- A SET whose `jti` is longer than 255 characters is rejected as `invalid_request`
  (`NimbusSsfSetVerifier.MAX_JTI_LENGTH`). The JDBC stores keep the `jti` in a column of that
  length, so such a SET could neither be remembered nor acknowledged and was delivered again for
  good.
- `client_secret_basic`: client id and secret are form-urlencoded before they are joined and
  Base64-encoded, as RFC 6749, section 2.3.1 requires, see Fixed. Nothing changes for credentials of
  letters, digits, `-`, `_`, `.` and `*`. An authorization server that does not decode the
  credentials, against the RFC, no longer accepts others; use
  `client-authentication-method=post` there.
- `easyssf.receiver.oauth2.token-uri` has to pass the URI policy of the transmitter like the other
  endpoints: `https`, or `http` on the loopback interface, unless `allow-insecure-http` is set. The
  application does not start otherwise. The check is in `SsfTransmitterFactory` of the Spring Boot
  starter; the Quarkus extension can do the same with `SsfTransmitterUriPolicy.checkEndpoint`.
- `SsfTokenRevocationEventHandler` treats every event type but `CaepSessionRevoked` as a user event,
  see Fixed. A new constructor takes the session and the user event types apart, as
  `SsfSessionTerminationEventHandler` does.
- A rejected SET counts in `easyssf.receiver.sets` with the `transmitter` tag `unknown` unless its
  `iss` is a transmitter of the receiver, see Fixed. `SsfReceiverMetrics.setReceived` is called
  with `null` for the transmitter then. `SsfSetVerifier` has a new default method
  `knowsIssuer(String)`, which `NimbusSsfSetVerifier` and `IssuerRoutingSsfSetVerifier` implement;
  a verifier of one's own that wraps one of them, as a lambda for instance, should pass it on or all
  rejected SETs count as `unknown`.
- A SET of a poll response that fails for another reason than the expected ones, a store that
  throws for instance, no longer fails the poll: it is logged, left unacknowledged and shown by
  `SsfPoller.getLastPollError()` (`pollError` in the health details), and the SETs that came with
  it are processed. `SsfPoller.pollNow()` no longer throws in that case.
- A poll response has to be one: a JSON object with a `sets` member that is a JSON object, empty if
  there are no SETs (RFC 8936, section 2.3), see Fixed. An answer with status `200` and an empty
  body, another document, no `sets` or a `sets` that is an array or a string fails the poll like a
  failed request, where it was taken for "no SETs" before. For a transmitter that answers a poll
  without SETs with an empty body or without `sets`, against the RFC, set
  `easyssf.receiver.poll.allow-empty-response=true` (`SsfPoller.setAllowEmptyResponse`), which the
  Quarkus extension can mirror; the first such answer is logged with a warning. A `sets` that is
  not a JSON object fails the poll in any case.

- The conformance tests run `release-v5.3.5` of the OpenID conformance suite (was `release-v5.3.2`),
  pinned by digest in `ConformanceSettings` of `easyssf-test-conformance`. The SSF receiver tests of
  the suite did not change between the two releases.

### Added

- An OIDC client that keeps its sessions with Spring Session has them terminated in the session
  store, for all its instances (#100). When the application has a session repository that finds
  sessions by principal name (`FindByIndexNameSessionRepository`: the JDBC repository, the Redis one
  with `spring.session.data.redis.repository-type=indexed`), the Spring Boot starter configures a
  `SpringSessionSsfSessionTerminator` in place of the `HttpSessionSsfSessionTerminator`, which only
  knows the sessions of the servlet container of the instance that received the event. The stores
  of Spring Session have no other index than the principal name, so the sessions are looked up by
  the user of the event, the `sub` by default, and the `SsfSessionMatcher` decides about each as
  before: a subject with a user and a session ends that session, an `iss_sub`, an opaque `sub`, a
  `scim` resource or `aliases` the sessions of the user. A subject without the `sub` of its user, an
  email address or a session alone, ends no session there and is logged with a warning; a
  `SsfPrincipalNameResolver` bean tells the principal names for such subjects, and for an
  application whose principal name is not the `sub`. A session repository of Spring Session that
  does not find sessions by principal name is warned about on startup, as events cannot terminate
  its sessions. Spring Session is an optional dependency of the starter; nothing changes for an
  application without it. Tested with the JDBC repository on H2 and with both Redis repositories on
  Redis 8.4.
- A push endpoint per transmitter, next to the one for all of them (#97).
  `easyssf.receiver.push.endpoints=per-transmitter` gives every transmitter that delivers by push an
  endpoint at the endpoint path followed by its name, `/ssf/push/default` and `/ssf/push/<name>`,
  as Spring Security's OAuth 2.0 client has a callback per registration; `both` keeps the shared
  endpoint as well, and `shared`, the default, changes nothing. The endpoint of a transmitter checks
  the `expected-auth-header` of that transmitter before it reads the body, which the shared endpoint
  of a receiver with several transmitters cannot, and rejects a valid SET of another transmitter of
  the receiver with `invalid_issuer`. A name that is not the one of a transmitter that pushes is
  answered with `404`. In `easyssf-receiver` this is `SsfPushHandler.authenticate(transmitterIssuer,
  authorizationHeader)` and `handle(transmitterIssuer, authorizationHeader, body)`, which the
  Quarkus extension can call from a route with the name of the transmitter to offer the same
  endpoints; `SsfPushEndpoint.handleForTransmitter` is the route of the Spring Boot starter.
- `SsfStreamVerification.setPendingStateLifetime(Duration)`, 5 minutes by default: how long the
  answer to a verification request is waited for, see Fixed. No property of the Spring Boot starter;
  the Quarkus extension needs none either unless it wants to expose the lifetime.
- `SsfPushHandler.authenticate(String)` checks the `Authorization` header of a push request before
  its body is read. The push endpoint of the Spring Boot starter calls it first, so a caller without
  the expected header no longer makes it read a body of up to 256 KiB. The endpoint of the Quarkus
  extension can do the same; `handle` checks the header as before, nothing changes for an endpoint
  that does not call the new method. With several transmitters the expected header depends on the
  issuer of the SET and the body is still read first.
- `TestTransmitter.pushAuthorizationHeader(String)` returns the `Authorization` header the receiver
  set for a stream, which the stream configurations the test transmitter returns do not contain.
- `TestTransmitter.publishJwks(List)` publishes keys of any type, for tests with a transmitter that
  does not sign with RSA.
- `TestTransmitter` authenticates clients without a secret (#92): `requirePrivateKeyJwt(JWK...)`
  makes the token endpoint verify the assertion of `private_key_jwt` (signature, `iss`, `sub`, `aud`,
  `exp`, a `jti` it has not seen), `requireClientAssertion(issuer, subject, JWK...)` one the platform
  issued for the client, such as the service account token of a Kubernetes pod, which
  `signClientAssertion` makes, and a transmitter created with an `SSLContext` serves `https` and,
  with `requireClientCertificate(X509Certificate)`, issues its token to the certificate of the TLS
  handshake only and accepts it at the stream management and poll endpoints only with that
  certificate (RFC 8705, sections 2 and 3). `clientAuthenticationFailures()` tells why a client was
  refused, and the new `TestTlsIdentity` makes the self-signed certificates, key stores and trust
  stores such a test needs. With them the receiver and the Spring Boot starter are tested from the
  token request to an acknowledged SET with the three methods; the Quarkus extension can test its
  `private-key-jwt`, `client-assertion` and mutual TLS configuration the same way. A token request with another grant
  than `client_credentials` is answered with `400 unsupported_grant_type` now (was `401`).

- The receiver can authenticate at the token endpoint with its TLS client certificate instead of a
  secret, OAuth 2.0 Mutual-TLS Client Authentication (RFC 8705, `tls_client_auth` and
  `self_signed_tls_client_auth`), for authorization servers that require it. New API:
  `ClientCredentialsSsfTransmitterTokenProvider.withTlsClientAuthentication`, which sends `client_id`
  and no secret, and the constructor `JdkSsfHttpClient(connectTimeout, readTimeout, sslContext)` for
  the key and trust material. The same HTTP client calls the transmitter, so certificate-bound access
  tokens (RFC 8705, section 3) work at the stream management and poll endpoints. The Quarkus
  extension can mirror both with a client authentication method and its TLS registry.
- The receiver can authenticate at the token endpoint with a JWT signed with its private key,
  `private_key_jwt` (OpenID Connect Core 1.0, section 9; RFC 7523). New API:
  `ClientCredentialsSsfTransmitterTokenProvider.withPrivateKeyJwt` for an RSA or EC key, with
  `setClientAssertionAlgorithm` and `setClientAssertionAudience`. In the Spring Boot starter:
  `easyssf.receiver.oauth2.client-authentication-method=private-key-jwt` and
  `easyssf.receiver.oauth2.private-key-jwt.*` (`private-key`, `private-key-password`, `key-id`,
  `algorithm`, `audience`). The Quarkus extension can mirror the method and the key.
- The receiver can authenticate at the token endpoint with a JWT it is given instead of one it signs
  (RFC 7523, section 2.2), for platforms that issue a token for the workload, such as the projected
  service account token of a Kubernetes pod. New API: `SsfClientAssertionProvider`, the interface to
  obtain the assertion, `FileSsfClientAssertionProvider`, which reads it from a file for every token
  request, and `ClientCredentialsSsfTransmitterTokenProvider.withClientAssertion`, where the client
  id is optional. In the Spring Boot starter:
  `easyssf.receiver.oauth2.client-authentication-method=client-assertion` with
  `easyssf.receiver.oauth2.client-assertion.file` or a `SsfClientAssertionProvider` bean, and the
  overload `SsfTransmitterFactory.tokenProvider(name, properties, httpClient, clientAssertionProvider)`.
  The Quarkus extension can mirror the method, the file and the interface.
- Spring Boot starter: `easyssf.receiver.oauth2.client-authentication-method=tls-client-auth`, which
  needs no `client-secret`, and `easyssf.receiver.http.ssl.bundle`, the SSL bundle with the client
  certificate and trust material for calls to the transmitter and the token endpoint. It applies to
  the `RestClient`, the HTTP client of the JDK and the JDK client of a long poll
  (`SsfTransmitterFactory.sslBundle`, and overloads of `pollHttpClient` and `builder` that take the
  bundle).

### Fixed

- `SsfPoller.stop()` no longer fails when the acknowledgement store does, a database that is
  shutting down for instance: the flush of the pending acknowledgements is best effort, and the
  first look at the store was outside of what catches its failures. `SsfTransmitter.stop()` and
  `SsfTransmitters.stop()` stop every part and every transmitter whatever the one before did, with
  a warning for one that failed; a poller that failed to stop kept its stream registration and the
  transmitters after it running.
- The requests `SsfPoller.stop()` sends for the pending acknowledgements are given the rest of its
  5 seconds as their timeout, where the HTTP client takes a timeout per request (`JdkSsfHttpClient`
  does, the `RestClient` of the Spring Boot starter waits as long as it is configured to). The time
  was only checked between two requests before, so one request a transmitter did not answer held
  the shutdown up for the read timeout of the client.
- The timeout of `JdkSsfHttpClient` is for the response as a whole. It ended with the head of the
  response: a server that sent the head and then the body late, or never, held the caller up for as
  long as it liked, the polling thread or the shutdown for instance. A response whose body is not
  complete within the timeout of the request, or else the read timeout of the client, now fails
  like one that did not come at all, with an `HttpTimeoutException`. The time is kept by a thread of
  the client (`easyssf-http-timeout`, a daemon that ends when idle) and so holds when the common
  pool of the application is busy. A failure that is not a timeout, a response larger than
  `setMaxResponseSize` for instance, is reported as what it is, however short the timeout.
- A poll endpoint that answers with something else than a poll response no longer looks healthy. A
  `200` with `{"sets": []}`, with `{}` or without a body counted as a poll that found no SETs: the
  time of the last successful poll moved on, the health indicator stayed `UP` and the metrics
  counted a success, while the transmitter delivered nothing. Such an answer now fails the poll with
  a message that names RFC 8936, shows in `SsfPoller.getLastPollError()` and counts as a failure.
  The acknowledgements the request carried stay pending and are sent again, as nothing tells that
  the transmitter took them. See Changed for the setting that accepts an answer without `sets`.
- `SsfPoller.stop()` sends all pending acknowledgements, not only the first batch. A request carries
  at most `setMaxAckBatch` of them, 1000 by default, and the flush on stop made one request, so with
  more pending the rest was lost with an in-memory store and the transmitter delivered those SETs
  again. The poller now sends batch after batch, for 5 seconds at most, and stops when a request
  fails or leaves as many pending as before.
- `InMemorySsfTokenRevocationStore` no longer goes through all revocations with every new one,
  which made a burst of revocations take quadratic time, seconds for some ten thousand. Expired
  revocations are removed at most once a minute, or once per `ttl` if that is shorter; they are no
  longer answered from the moment they expire, as before, and do not count for a revocation of the
  same subject that follows. What the store keeps for a subject that is revoked again is decided by
  the new protected method `merge`, for a subclass with another rule.
- SETs are no longer rejected with `invalid_key` while the JWK Set of the transmitter cannot be
  retrieved. Nimbus fetches a JWK Set at most twice in 30 seconds; the fetches it refused during an
  outage were taken for a key missing from a JWK Set fetched a moment ago. From the third SET within
  that time on a push was answered with `400` instead of `503`, and a polled SET was reported to the
  transmitter as invalid and never delivered again. Such SETs are now left for a redelivery like the
  first two.
- The `Authorization` header of the push endpoint could end up in the log and in the health details
  (`streamRegistrationError`): the message of an `SsfStreamException` carried the response body of
  the transmitter, and a transmitter that echoes the rejected stream configuration returns the
  `authorization_header` with it.
- A changed `easyssf.receiver.push.expected-auth-header` did not reach an existing stream: the
  registrar reused a stream with the desired delivery and events without sending the header, the
  transmitter went on sending the former one and every push was answered with `401`.
- The `transmitter` tag of `easyssf.receiver.sets` took the `iss` of a rejected SET as it was, which
  is not verified at that point: whoever could reach the push endpoint could create a meter per
  request with made-up issuers.
- A user event such as `CaepCredentialChange` or `RiscAccountDisabled` configured in
  `easyssf.receiver.resource-server.event-types` only revoked the access tokens of one session when
  its subject named a session next to the user. It now revokes all tokens of the user issued up to
  the event, as the OIDC client integration ends all sessions of the user.
- One SET a store failed on ended the poll without an acknowledgement, and as the transmitter
  returned it with every poll, the SETs after it in the response were never handled.
- With long polling, a SET that could not be handled (a failing handler, another instance at work
  on it) made the poller send the next request at once, again and again, as the transmitter returns
  such a SET immediately. The poller now waits the interval unless a SET was acknowledged or
  reported.
- A verification SET that was delivered again, after a handler failed on it or as a duplicate, was
  rejected with `invalid_state` when another verification was pending or
  `rejectUnrequestedState` was set: its state was used up by the first delivery. An answered state
  is now accepted again for the lifetime of a verification request.
- `client_secret_basic` failed with a client id or secret that contains characters form-urlencoding
  changes (`+`, `%`, `/`, `:`, a space, ...) against servers that decode the credentials as RFC 6749
  requires, Keycloak and Spring Authorization Server among them.
- A verification request that was never answered made `SsfStreamVerification` reject every later
  verification event with another `state` as `invalid_state`, until the application was restarted.
  With several instances that is the rule rather than the exception, as the answer may be pushed to
  another instance than the one that asked. A request is now forgotten after 5 minutes, and at most
  100 are waited for at a time.

## [0.8.0] - 2026-12-05

A release of maintenance that keeps the version in step with the ports for Go, .NET, Python
and Rust. The protocol behaviour, the API, the properties and the database tables are those of
0.7.0. The Quarkus extension has nothing to mirror when it adopts this release.

### Changed

- The Spring Boot starter is built and tested against Spring Boot 4.1.3 (was 4.1.2), and with it
  against the Spring Security 7.1 patch release that version manages.
- The Keycloak of the examples is 26.8.2-3 (was 26.8.1).

## [0.7.0] - 2026-10-30

A release of hardening. A host name like `127.attacker.example` no longer passes for
loopback, the poll endpoint is held to the same URI policy as the metadata endpoints
before the access token goes to it, and responses from the transmitter are bounded,
4 MiB by default. Every stream configuration the transmitter returns has its issuer
checked, not only a created one. Stopping and starting a poller or a registrar again
no longer leaves a thread or a stream behind, and the pending-acks gauge no longer
turns `NaN`. The Quarkus extension mirrors the new `SsfPoller.setUriPolicy` and the
maximum response size when it adopts this release.

### Security

- A host name that merely starts with `127.`, such as `127.attacker.example`, counted as a loopback
  address and was allowed to use plain `http` under the default URI policy. `SsfTransmitterUriPolicy`
  now takes only `localhost` and names under it, IPv4 addresses in `127.0.0.0/8` and `::1` (also as
  the IPv4-mapped `::ffff:127.0.0.1`) for loopback, the same rule as the Go library.
- The poll endpoint is held to the URI policy of the transmitter's metadata endpoints before the
  access token is sent to it, whether it was configured (`easyssf.receiver.poll.endpoint-url`, checked
  at startup) or taken from the stream configuration the transmitter returned: `https`, or `http` on
  loopback addresses only, unless `allow-insecure-http` is set. New API: `SsfPoller.setUriPolicy`,
  which the Quarkus extension can wire to its insecure-http setting.
- Response bodies the receiver reads from the transmitter (metadata, JWK Set, stream configurations,
  poll responses) are bounded, 4 MiB by default; a larger response fails the call as if the
  transmitter were unavailable instead of being buffered. New API: `JdkSsfHttpClient.setMaxResponseSize`
  and `SsfHttpResponse.readBody` for other `SsfHttpClient` implementations, and the property
  `easyssf.receiver.http.max-response-size` of the Spring Boot starter, which the Quarkus extension
  can mirror.

### Changed

- `SsfStreamClient` checks the issuer of every stream configuration the transmitter returns, not only
  of a created one: `getStream`, `getStreams`, `updateStream` and `replaceStream` throw
  `SsfStreamIssuerMismatchException` as `createStream` did, as the SETs of a stream with another
  issuer would not verify. `SsfStreamRegistrar` deletes a stream it created with the wrong issuer, as
  before, and leaves an existing one alone; it fails without retrying either way.

### Fixed

- A SET the poll response lists under a key other than its `jti` (RFC 8936, section 2.4) is reported
  to the transmitter as `invalid_request` under that key instead of being handled and acknowledged
  under a key that is not its own.
- `SsfPoller.stop()` followed by `start()` while a handler was still running left the old polling
  thread alive next to the new one once the handler returned; a polling thread now ends as soon as it
  is no longer the poller's thread. `stop()` logs when the thread is still busy after five seconds.
- `SsfStreamRegistrar.start()` is idempotent and `stop()` waits for the registration thread to end
  before deleting the stream. A registration that completes after `stop()` publishes nothing and
  deletes a stream it created on the way if the registrar deletes on shutdown; if the registrar was
  started again meanwhile, it leaves that stream to the new registration, which adopts it if it finds
  it and deletes it once it publishes another one; a stream whose deletion is under way is not adopted.
  `stop()` deletes only a stream published since the last `stop()`, not again the one that `stop()`
  deleted before.
- The `easyssf.receiver.poll.pending-acks` gauge no longer turns `NaN` after a garbage collection.
  Micrometer refers to what a gauge reads weakly, and the poller handed it a method reference
  nothing else held on to; the poller now keeps that reference for as long as it lives, so the
  gauge does too. The JDK 27 job of the CI collected it first.
- The conformance tests start again on GitHub's current Ubuntu runners: their MongoDB is 9.0.4 now,
  pinned by digest. MongoDB 8.0 and newer exit at startup on a Linux kernel from 6.19 up to 7.0.13,
  and before 9.0.4 they took Ubuntu's 7.0 kernels for 7.0.0 (SERVER-121912, SERVER-131779), so the
  suite found no database and the nightly run failed since the runner image of 2026-10-18.

## [0.6.0] - 2026-10-12

A receiver has to know the audience of its SETs. A Spring Boot receiver that configured
neither `expected-audience` nor a stream of its own accepted SETs the transmitter issued for
other receivers; it no longer starts until it names an audience, a stream, or
`set-validation.allow-any-audience`. Two more lessons of the .NET port: revocations are
remembered for a day instead of an hour, and a handler that runs longer than the dedup
lease keeps its SET, as the claim is renewed meanwhile (new API: SsfJtiDedupStore.renew,
SsfSetProcessor.setClaimRenewal). The conformance tests run release 5.3.2 of the OpenID
conformance suite, the first with the complete SSF receiver tests. The Quarkus extension
mirrors the new property, the TTL default and the claim renewal when it adopts this release.

### Added

- `SsfJtiDedupStore.renew` extends the claim of a SET whose handlers are still running, and
  `SsfSetProcessor.setClaimRenewal` renews it at an interval; the in-memory and the JDBC store
  implement it, a custom store inherits a renewal that changes nothing. The Spring Boot starter
  renews every third of `easyssf.receiver.dedup.lease`, so the lease no longer has to be longer than
  the longest handler; the Quarkus extension can wire the same. `SsfSetProcessor` is `AutoCloseable`
  now, `close()` stops the renewal thread.
- `easyssf.receiver.set-validation.allow-any-audience` accepts SETs whatever their `aud` when the
  receiver has no way to know the audience, for a transmitter that sends none. A property the Quarkus
  extension mirrors.

### Changed

- **A receiver has to know the audience of its SETs.** Without `easyssf.receiver.expected-audience`
  and without a stream it registers or looks up (`stream.management=receiver`, `stream.id`) the
  Spring Boot receiver no longer starts with a warning but fails, naming the three ways out: the
  property, the stream, or `set-validation.allow-any-audience=true`. Where the audience comes from the
  stream, a SET that arrives before the stream is known is no longer accepted unchecked: a pushed one
  is answered with `503`, a polled one left unacknowledged, and the transmitter delivers it again. A
  stream without `aud` rejects SETs as `invalid_audience` unless the option is set.
  `NimbusSsfSetVerifier` keeps accepting any audience when none is configured, RFC 8417 only
  recommends `aud`; a receiver built by hand decides.
- `easyssf.receiver.resource-server.revocation-ttl` defaults to `24h` instead of `1h`: with the old
  default a revoked access token of a realm with longer-lived tokens was valid again after an hour.
  The TTL has to be at least the maximum lifetime of the tokens it guards.
- The conformance tests run `release-v5.3.2` of the OpenID conformance suite, the first release with
  the SSF receiver tests as they are on the suite's master, pinned by digest in `ConformanceSettings`
  of `easyssf-test-conformance` instead of the suite's moving `latest` build. The `Conformance`
  workflow runs every night.

## [0.5.0] - 2026-10-06

The first poll follows the registration of the stream at once: the registrar wakes the
poller up, and a poller that starts before the stream is registered looks again after a
second instead of waiting the full interval. New API for that: SsfStreamRegistrar.addListener,
SsfPoller.wakeUp and setEndpointRetry.

### Added

- `SsfStreamRegistrar.addListener` tells a listener when the stream is registered, and
  `SsfPoller.wakeUp()` ends the pause between two polls. `SsfTransmitter` wires the two, so the first
  poll follows the registration of the stream at once; the Spring Boot starter and the Quarkus extension
  build their transmitters through it.

### Fixed

- `SsfPoller` looks again after one second (`setEndpointRetry`) while the poll endpoint of the stream
  is not known yet, instead of waiting the full interval: an application whose stream was still being
  registered when the poller started polled for the first time up to an interval later.

## [0.4.0] - 2026-10-06

One schema change: the column PROCESSED_AT of EASYSSF_PROCESSED_SET becomes
STATE_CHANGED_AT, which is what it has held since 0.3.0. Run the migration
script V0_4_0__state_changed_at.sql, or let the receiver rename it on startup  
where it may create tables.

### Changed

- The column `PROCESSED_AT` of `EASYSSF_PROCESSED_SET` is now `STATE_CHANGED_AT`: since 0.3.0 it has
  recorded the time of the claim as well as that of the completion, and it fences the claim. Existing
  tables need `ALTER TABLE EASYSSF_PROCESSED_SET RENAME COLUMN PROCESSED_AT TO STATE_CHANGED_AT` (the
  migration script `V0_4_0__state_changed_at.sql`; `RENAME COLUMN` works on H2, PostgreSQL and MySQL 8),
  applied on startup where tables may be created and named in the error otherwise.

## [0.3.0] - 2026-10-06

POLL delivery that survives restarts and runs on several instances: acknowledgements wait in a
store, optionally in the database, long polling keeps a request outstanding, and a SET is claimed
while its handlers run so that two instances never acknowledge a SET one of them failed on.
The JDBC schema gained a column and a table; migration scripts and startup upgrades come with it.
Handlers get typed access to CAEP and RISC events with `SsfCaepEventHandler` and `SsfRiscEventHandler`,
and the documentation now says in plain words that processing is at least once, with `idempotencyKey()`
as the key for a handler's side effects.

### Added

- POLL delivery keeps the acknowledgements and error reports it owes the transmitter in an
  `SsfPollAckStore` until a poll request has carried them: in memory by default, or durably with
  `JdbcSsfPollAckStore` (table `EASYSSF_POLL_ACK`, auto-configured with the other JDBC stores,
  `easyssf.receiver.jdbc.ack-retention`), so that a SET handled right before a restart is
  acknowledged afterwards instead of being delivered again. `SsfPoller.stop()` sends the pending
  acknowledgements with a last request; the health details show them as `pendingAcks` and the
  gauge `easyssf.receiver.poll.pending-acks` counts them.
- Long polling (RFC 8936, section 2.5): `SsfPoller.setLongPolling(hold)` keeps one request
  outstanding that the transmitter holds until SETs are available; `easyssf.receiver.poll.long-polling`
  and `poll.long-polling-hold` in the Spring Boot starter, off by default. `SsfHttpRequest` carries an
  optional timeout per request. `TestTransmitter` holds long polls for `setLongPollHold`.
  `SsfPoller.setThreadFactory` lets a framework create the polling thread, or use a virtual one.

- A SET is claimed in the `SsfJtiDedupStore` while its handlers run (`Claim.IN_PROGRESS`): another
  instance that receives it meanwhile neither handles nor acknowledges it (`SsfSetInProgressException`,
  metrics outcome `in_progress`), so a handler failure on the first instance is not masked. A claim
  older than the lease (`easyssf.receiver.dedup.lease`, 60 seconds) counts as abandoned and the SET is
  handled again. The claim carries a token that fences it: an instance whose handlers outlived the
  lease can neither complete nor forget the claim of the instance that took the SET over.

- `SsfEventToken.idempotencyKey()` and `SsfEventContext.idempotencyKey()`, the issuer and `jti` of a
  SET, as the key for the side effects of a handler: processing is at least once, which the
  documentation now says in those words.
- Typed CAEP and RISC events: `SsfCaepEventHandler` and `SsfRiscEventHandler` dispatch the events of a
  SET to a method per event (`onSessionRevoked`, `onAssuranceLevelChange`, `onAccountDisabled`, ...),
  with `SsfCaepEvent` and `SsfRiscEvent` from `easyssf-core` for the claims the specifications define
  (`eventTimestamp()`, `initiatingEntity()`, the localized `reasonAdmin()` and `reasonUser()`,
  `credentialType()`, `currentLevel()`, `changeDirection()`, `reason()`, `newValue()`, ...). An event
  type in the CAEP or RISC namespace that easyssf does not know yet is `SsfCaepEventKind.OTHER` or
  `SsfRiscEventKind.OTHER` and reaches `onOtherCaepEvent` or `onOtherRiscEvent`. `SsfEventContext.eventFor`
  stays for raw access. `SsfEventTypes` gained `RiscSessionsRevoked` (deprecated by RISC, still sent) and
  `isCaepEvent`/`isRiscEvent`; `SsfEventTimestamps` reads an `event_timestamp` in seconds or milliseconds.
- Schema migration: `easyssf-receiver-jdbc` ships versioned migration scripts in
  `org/easyssf/receiver/jdbc/migration/` (Flyway naming, plain SQL), and `JdbcSsfSchema.prepareTable`
  adds the columns a release introduced to an existing table where it may create tables
  (`initialize-schema` `embedded` or `always`); otherwise it names the statements to run.

### Changed

- `SsfJtiDedupStore` has `claim`, which returns a `Claim` with the `State` of the SET and the token of
  the claim granted, and `processed` and `forget`, which take that claim; `seenBefore` is a deprecated
  default method. The table `EASYSSF_PROCESSED_SET` gained the column `STATE`; existing tables need
  `ALTER TABLE EASYSSF_PROCESSED_SET ADD STATE VARCHAR(16) DEFAULT 'PROCESSED' NOT NULL` (the migration
  script `V0_3_0__dedup_state_and_poll_acks.sql`), applied on startup where tables may be created and
  named in the error otherwise.
- The schema of `easyssf-receiver-jdbc` has a third table, `EASYSSF_POLL_ACK`; create it with the
  statements of `schema.sql` where the tables are not created on startup.
- `SsfPoller` polls on a thread of its own instead of a scheduled executor, and the in-memory stores
  lock with `ReentrantLock` instead of `synchronized`, which pins virtual threads before JDK 24.
- `SsfJdbcOperations.query(sql, maxRows, mapper, args)` limits a result through the JDBC driver, so
  the stores need no dialect-specific SQL; the JDBC stores are now tested on MySQL as well as on H2
  and PostgreSQL.

## [0.2.0] - 2026-10-04

SCIM Events (RFC 9967) for the receiver: the event types, the `scim` subject, a typed payload and a
handler that dispatches by operation, with a provisioning example. Pull requests now build on CI,
and the README presents plain Java, Spring Boot and Quarkus side by side, with a README of its own
for the Spring Boot starter.

### Added

- SCIM Events (RFC 9967): the event types under `urn:ietf:params:scim:event:` with aliases
  (`ScimProvCreateFull`, `ScimProvDeactivate`, ...), the `scim` subject identifier format with
  `SsfScimSubject` for the resource it names, `SsfScimEvent` for the typed payload (`data`,
  `attributes`, `version`, the asynchronous response) and `SsfScimEventHandler`, which dispatches
  the SCIM Events of a SET to a method per operation. `SsfSubjectClaimsMatcher` matches a `scim`
  resource with a logged-in user by configurable pairs of SCIM attribute and claim
  (`easyssf.receiver.oidc-client.scim-attribute-claims`), by default `externalId` and `id` against
  `sub` and `userName` against `preferred_username`, so `ScimProvDeactivate` and `ScimProvDelete`
  can terminate sessions.
- `example-scim-provisioning`: a Spring Boot example that mirrors SCIM `Users` into a local directory
  with `SsfScimEventHandler`, driven by the `TestTransmitter` of `easyssf-test` because Keycloak does
  not emit SCIM Events.

## [0.1.0] - 2026-10-03

The first release: a receiver for the OpenID Shared Signals Framework 1.0, as a framework-free
Java library and as a Spring Boot 4.1 starter.

### Added

- `easyssf-core`: the vocabulary of the protocol. Security Event Tokens, the event types of
  SSF, CAEP and RISC with aliases (and your own), subjects with every RFC 9493 identifier
  format and the members of complex subjects, transmitter metadata and stream configurations,
  all as immutable value objects.
- `easyssf-receiver`: SET verification with Nimbus (RS256 by default, any asymmetric algorithm
  by configuration), push delivery (RFC 8935) and polling (RFC 8936) with rate-limit handling,
  stream management and verification against the transmitter, de-duplication by `jti`,
  issuer-scoped session and token revocation, several transmitters per receiver routed by
  issuer, Micrometer metrics, and virtual-thread friendly locking.
- Strict by default: the top-level `sub_id` of SSF 1.0 is required (`SubjectCompatibilityMode.LEGACY`
  accepts transmitters following earlier drafts), verification events must name the stream,
  subject members a transmitter declares critical must be understood by the application,
  transmitter issuers and endpoints must use HTTPS (`SsfTransmitterUriPolicy.INSECURE` for
  tests).
- `easyssf-receiver-jdbc`: the processed-SET and revocation stores on JDBC, plain SQL, tested
  on H2 and PostgreSQL.
- `easyssf-receiver-spring-boot-starter`: auto-configuration for the servlet stack, the push
  endpoint with Spring Security, resource-server token validation and OIDC client session
  termination on CAEP events, `JdbcTemplate` stores, an Actuator health indicator, and
  configuration for several transmitters under `easyssf.receiver.transmitters.<name>.*`.
- `easyssf-test`: `TestTransmitter`, an in-process transmitter for the tests of a receiver.
- `easyssf-test-conformance`: a Testcontainers harness that runs the receiver plans of the
  OpenID conformance suite; the Spring Boot starter passes the SSF 1.0 and CAEP Interop
  Profile plans, push and poll.
- Examples: a resource server and an OIDC client against Keycloak.
- The framework-free modules are Java modules; every artifact is signed, carries a CycloneDX
  SBOM and a self-contained POM.

[Unreleased]: https://github.com/easyssf/easyssf/compare/v0.9.0...HEAD
[0.9.0]: https://github.com/easyssf/easyssf/compare/v0.8.0...v0.9.0
[0.8.0]: https://github.com/easyssf/easyssf/compare/v0.7.0...v0.8.0
[0.7.0]: https://github.com/easyssf/easyssf/compare/v0.6.0...v0.7.0
[0.6.0]: https://github.com/easyssf/easyssf/compare/v0.5.0...v0.6.0
[0.5.0]: https://github.com/easyssf/easyssf/compare/v0.4.0...v0.5.0
[0.4.0]: https://github.com/easyssf/easyssf/compare/v0.3.0...v0.4.0
[0.3.0]: https://github.com/easyssf/easyssf/compare/v0.2.0...v0.3.0
[0.2.0]: https://github.com/easyssf/easyssf/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/easyssf/easyssf/releases/tag/v0.1.0
