# easyssf for coding agents

Read this first, then the [README](README.md) for what the library does and
[CONTRIBUTING.md](CONTRIBUTING.md) for how changes are built, tested and released. This file holds
what is not obvious from those two: how the code is organised, the conventions it follows, and the
commands that matter. A module with rules of its own has an `AGENTS.md` of its own; the closest
one applies.

## What this is

Java building blocks for the OpenID Shared Signals Framework (SSF 1.0) with CAEP, RISC and SCIM
Events (RFC 9967): a framework independent **receiver** library and a **Spring Boot starter**. A
receiver verifies Security Event Tokens (SETs, RFC 8417) a transmitter pushes (RFC 8935) or it
polls (RFC 8936), de-duplicates them, manages its stream at the transmitter and hands the events
to handlers. The code sits in the authentication path of its users, so correctness of
verification beats convenience everywhere. Status: experimental, pre-1.0, breaking changes are
acceptable when the CHANGELOG says so.

Maven multi-module build, Java 21, group id `org.easyssf`. Modules, in dependency order:

| Module | Holds | Depends on |
|---|---|---|
| `easyssf-core` | The vocabulary: SETs, subjects, event types, stream configuration, transmitter metadata, as immutable value objects; `org.easyssf.core.jdbc`, the access to a database the JDBC stores of both sides are built on; and `org.easyssf.core.http`, the HTTP client both sides call each other with | JDK only |
| `easyssf-test` | `TestTransmitter`, an in-process transmitter that signs and delivers SETs | core, Nimbus |
| `easyssf-receiver` | The receiver without a framework: verification, de-duplication, push and poll, stream management, handlers for revocation, session termination and SCIM | core, Nimbus JOSE + JWT, SLF4J; Micrometer optional |
| `easyssf-receiver-jdbc` | The JDBC stores (processed SETs, revocations) in plain SQL | receiver |
| `easyssf-test-conformance` | Starts the OpenID conformance suite with Testcontainers and drives its plans through its API; knows neither role | Testcontainers |
| `easyssf-test-conformance-receiver` | The suite's receiver plans against any receiver: the scenarios a receiver plays and the plan tests a framework's test class extends | test-conformance, receiver, JUnit |
| `easyssf-test-conformance-transmitter` | The suite's transmitter plans against any transmitter; not published while the transmitter is a proof of concept | test-conformance, core, JUnit |
| `easyssf-transmitter` | The transmitter without a framework, in memory unless given other stores: metadata, stream management, verification, and poll and push delivery through an outbox; a proof of concept for the types of core (#55), not published | core, Nimbus JOSE + JWT, SLF4J |
| `easyssf-transmitter-jdbc` | The JDBC stores of the transmitter in plain SQL: the outbox with its lock, streams and their subjects; not published | transmitter |
| `easyssf-receiver-spring-boot-autoconfigure` | Properties, auto-configuration, push endpoint, resource server and OIDC client integration | receiver, Spring Boot 4.2, Spring Security 7.2 |
| `easyssf-receiver-spring-boot-starter` | Only the dependency and a `package-info.java` | autoconfigure |
| `easyssf-receiver-spring-boot-examples` | Resource server and OIDC client against Keycloak, SCIM provisioning against a demo transmitter; not published | starter |
| `easyssf-receiver-spring-boot-conformance-tests` | The Spring Boot receiver under test and the four plan tests, not published | starter, test-conformance-receiver |
| `easyssf-transmitter-spring-boot-autoconfigure` | Properties, auto-configuration, the endpoints of the transmitter in Spring MVC and their security filter chain, Spring Authorization Server as the transmitter, the JDBC stores and metrics; not published | transmitter, transmitter-jdbc, Spring Boot 4.2, Spring Security 7.2 |
| `easyssf-transmitter-spring-boot-starter` | Only the dependency and a `package-info.java`; not published | transmitter autoconfigure |
| `easyssf-transmitter-spring-boot-examples` | A Spring Authorization Server as the transmitter and an OAuth 2.0 client that receives its events, an application that is receiver and transmitter at once, an application with a transmitter per tenant, and a transmitter for the events of the OpenID WISE profile; not published | transmitter starter, receiver starter |
| `easyssf-transmitter-spring-boot-conformance-tests` | The Spring Boot transmitter under test and the four plan tests, not published | transmitter starter, test-conformance-transmitter |

The Spring Boot modules are the reference integration; the receiver library is what other
frameworks build on. New protocol behaviour goes into `easyssf-receiver`, new vocabulary into
`easyssf-core`, Spring only into the autoconfigure module.

## Downstream consumers

The Quarkiverse extension [quarkus-openid-ssf](https://github.com/quarkiverse/quarkus-openid-ssf)
is built on `easyssf-receiver` (its `SsfReceiverProducers` wires the processor, verifier,
registrar and poller; `SsfReceiverConfig` maps its properties onto the library's setters) and
pins a released version. Consequences for a change here:

- The public API of `easyssf-core` and `easyssf-receiver` is consumed outside this repository.
  A renamed or removed type, method or setter, a changed default, or a new mandatory setting is a
  breaking change: say so in the CHANGELOG under its own heading, and prefer adding over
  changing. Additions the extension should pick up (a new event family, a new property of the
  Spring Boot starter that has a Quarkus counterpart) are worth a sentence in the CHANGELOG too,
  so the extension's next update knows what to mirror.
- The extension inherits the conformance results of the library, so the conformance tests here
  are its safety net as well.

## Build and test

```sh
./mvnw install                                   # the normal build, formatting check included
./mvnw spotless:apply                            # format; the build fails on unformatted sources
./mvnw -q -o -pl easyssf-receiver -am test       # one module and what it depends on, offline
./mvnw -o -pl easyssf-receiver-spring-boot-autoconfigure -am test
./mvnw -DskipTransmitter install                 # what a release builds: without the transmitter
```

- The modules of the transmitter are in the profile `transmitter` of the root POM, active unless
  `-DskipTransmitter` is given. A release and the Spring job of the CI build without them; a
  change to core or the receiver has to build that way too, so nothing published may depend on a
  transmitter module.

- Always pass `-am` when building a subset. Without it Maven takes the modules upstream from the
  local repository, where they may predate your change, and the compiler reports packages that do
  not exist.
- `-o` (offline) is fine for everything but dependency updates; `-q` keeps the output short, then
  check `target/surefire-reports/*.xml` for `failures="0"` and `errors="0"`.
- Three test groups are excluded from the normal build and need Docker: the `database` tag of
  `easyssf-receiver-jdbc` and `easyssf-transmitter-jdbc` (PostgreSQL, MySQL and MariaDB,
  `-Pdatabase-tests`; Oracle Database and SQL Server are a fourth group of both modules,
  `-Pexternal-database-tests`, that no build and no CI job runs, see the README of
  `easyssf-transmitter-jdbc`), the `redis` tag of
  `easyssf-receiver-spring-boot-autoconfigure` (Spring Session on Redis, `-Predis-tests`) and the
  `conformance` tag of the conformance tests (`-Pconformance`, minutes per plan). Run them only when
  a change touches the stores, the termination of sessions or the conformance harness, and say so.
- Spotless applies the Spring Java Format conventions (`etc/eclipse-formatter.prefs`): 4 spaces,
  120 columns of code and 90 of javadoc, `this.` for fields, import order `java|javax|jakarta, org, com, others, static`,
  every component of a record on a line of its own with the closing parenthesis on the next.
  Run `spotless:apply` rather than formatting by hand.

## Code conventions

- **Names.** Every public type is prefixed `Ssf` (`SsfSubject`, `SsfEventHandler`,
  `SsfScimEvent`; the one exception is what serves the SSE drafts only, prefixed `Sse`:
  `SseTransmitterMetadataProvider`, `SseDefaultTransmitterMetadataProvider`) and lives in a package named after its concern (`event`, `set`,
  `stream`, `session`, `revocation`, `scim`, ...). Tests are `<Type>Tests`, JUnit 5 with AssertJ, test
  method names are sentences (`subjectFallsBackToEventSubjectOfEarlyDrafts`).
- **Value objects are records**, immutable, with collections defensively copied in the compact
  constructor through `SsfCollections.copyOf` and nulls normalised to empty. Arguments are checked
  with `SsfAssert`. Factories are static `from(...)` (lenient, returns `null` or an empty value for
  input that does not fit) and `of(...)`. A value object with more than five components, or with
  members that may be left out, is a final class with a builder instead (`SsfStreamRequest`,
  `SsfStreamConfiguration`); `parse(...)` is the strict counterpart of `from(...)`, for input that
  has to be refused when it does not fit.
- **A javadoc comment belongs to a declaration.** One that an edit left between a method and its
  own javadoc, or above a blank line, fails the `jdk` job of the CI (javac's `dangling-doc-comments`
  lint, JDK 23 or newer, profile `dangling-doc-comments`); Java 21 builds do not notice. When you
  insert a method, anchor on the javadoc above the neighbour, not on its signature.
- **Protocol facts carry their source.** Javadoc and comments cite the specification and section
  (`SSF 1.0 8.1.4.1`, `RFC 9967, section 2.4`) and name the real-world deviation they tolerate
  (`// CAEP defines seconds since epoch, some transmitters send milliseconds`). Keep that habit;
  a reader must be able to check a rule against the spec.
- **Event types are URIs; aliases are a convenience.** `SsfEventTypes` maps aliases such as
  `CaepSessionRevoked` to URIs and back; everything that takes an event type accepts both and
  resolves with `SsfEventTypes.resolve`. A new event family gets constants, aliases registered in
  the static block, and a mention in the class javadoc.
- **Strict by default, lenient by configuration.** The receiver rejects what the specification
  forbids (`invalid_request`), and tolerates older drafts or known transmitter quirks only behind
  an explicit mode (`SubjectCompatibilityMode.LEGACY`, `SsfTransmitterUriPolicy.INSECURE`), each
  documented in the README.
- **Handlers are idempotent** and a SET that any handler fails on is delivered again. State that
  must survive a restart belongs in a store interface with an in-memory and a JDBC implementation.
- **Java modules.** `core`, `test`, `receiver`, `receiver-jdbc`, `transmitter` and
  `transmitter-jdbc` have a `module-info.java`; a new
  package needs an `exports` line or the dependants do not compile, and a new test package needs
  an `--add-opens` line in the module's `ide.test.add-opens` property or the IDE cannot run its
  tests (Maven can, see CONTRIBUTING.md). Micrometer stays `requires static`.
- **Logging** is SLF4J with string concatenation in the receiver (the messages are built once per
  event) and named by the event alias, e.g. `CaepSessionRevoked: terminated 2 session(s) of ...`.
  The Spring Boot autoconfigure module logs with `org.apache.commons.logging.Log` instead, as
  Spring Boot's own auto-configuration classes do; Spring bridges it to the logging of the
  application.
- No Lombok, no reflection-based mapping, no new runtime dependencies in `core` and `receiver`
  without discussion in the issue.

## Documentation that changes with the code

- `README.md` is the user document of the library and of the integrations as a whole; the Spring
  Boot specifics live in `easyssf-receiver-spring-boot-starter/README.md`. Every property of the two
  starters is in `doc/receiver-settings.md` and `doc/transmitter-settings.md`, with its default. A
  new property, alias, subject format or handler is documented in the right place in the same
  change.
- `doc/overview.md` explains the concepts both sides share, for a reader who does not know SSF.
- `doc/receiver.md` and `doc/transmitter.md` are the tours: what each side does and how it is
  used, for a reader who is new to it, with links into the READMEs for the detail. A new feature
  that a user has to know about to get started gets a sentence there; the reference stays in the
  READMEs.
- `CHANGELOG.md` follows Keep a Changelog. Add to the `Unreleased` section in the voice of the
  existing entries; the release workflow publishes that section as the release notes.
- `CONTRIBUTING.md` for build structure, CI and the release procedure. Do not change versions or
  the release procedure as part of a feature change.
- Module READMEs exist for the examples and the conformance tests.

## Working practice

- Every pull request refers to a GitHub issue (`Closes #N`); open one if there is none.
  Branches are named `gh-<issue>-<topic>`. Commits have a short imperative subject, a wrapped
  body that says what and why, and are signed off (`git commit -s`).
- `scratch/` is ignored by git: put plans, notes and throwaway scripts there, not into the tree.
- CI (`.github/workflows/ci.yml`) runs the cheap checks first: sign-off, then a link and spell check
  of the Markdown files for documentation changes, then formatting and the framework-free modules;
  the Spring Boot, multi-JDK and PostgreSQL jobs follow only when those pass. A change that touches
  only `.md` files runs no build at all. `status` is the required check.
- Do not commit, push, tag or publish unless asked. Do not run `docker compose down -v`, remove
  volumes or networks you did not create, or start the examples' Keycloak without checking for an
  existing compose project of the same name (see the examples' `AGENTS.md`).
- When a change touches verification, push handling or de-duplication, add the negative test
  (the SET that must be rejected) before the positive one, and run the full module test suite,
  not only the new test.
