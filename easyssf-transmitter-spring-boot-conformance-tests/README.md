# easyssf-transmitter-spring-boot-conformance-tests

The transmitter plans of the [OpenID conformance suite](https://gitlab.com/openid/conformance-suite)
against a Spring Boot application with
[`easyssf-transmitter-spring-boot-starter`](../easyssf-transmitter-spring-boot-starter) and Spring
Security. The suite plays the receiver. Not published.

```sh
./mvnw -o -pl easyssf-transmitter-spring-boot-conformance-tests -am -Pconformance test   # needs Docker
```

The same plans against a transmitter that keeps its streams and its outbox in PostgreSQL, through
the JDBC stores, and against one that delivers as several instances at once would:

```sh
./mvnw -o -pl easyssf-transmitter-spring-boot-conformance-tests -Pconformance test -Deasyssf.conformance.store=postgresql
./mvnw -o -pl easyssf-transmitter-spring-boot-conformance-tests -Pconformance test -Deasyssf.conformance.store=postgresql -Deasyssf.conformance.parallel=true
```

PostgreSQL is started for the run and its tables are dropped before every module.

- `CtsTransmitterApplication` is the transmitter under test. It is configured with
  `easyssf.transmitter.*` alone and adds the two things the suite needs: a `SsfSetPusher` that
  trusts the certificate of the suite, and CAEP events published when a verification is
  requested, as nobody triggers them.
- `SpringTransmitterConformanceTest` starts the application anew for every module, so no module
  sees the streams of another, on the port and with the TLS identity of
  [`easyssf-test-conformance`](../easyssf-test-conformance). The signing key is a JWK file all
  starts share.
- Four classes, one per plan and delivery method: `openid-ssf-transmitter-test-plan` and
  `openid-ssf-transmitter-caep-test-plan`, each polled and pushed, with a fixed access token
  (`ssf_auth_mode=static`). The module that asks for a second stream ends as skipped: a receiver
  has one stream.

The tests are tagged `conformance` and skipped by the normal build, which runs no test of this
module.
