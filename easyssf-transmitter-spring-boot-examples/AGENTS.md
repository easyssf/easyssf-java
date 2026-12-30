# easyssf-transmitter-spring-boot-examples

A Spring Authorization Server that is an SSF transmitter (`example-authorization-server`, port
9000), a Spring Security OAuth 2.0 client that receives its events (`example-oauth2-client`,
port 9001), and an application with a transmitter per tenant that stands on its own
(`example-multi-tenant-transmitter`, port 9002). Not published. The README walks through running
them.

- `example-transmitter` (port 9003) is the simplest thing the starter makes: configuration and
  one controller that publishes. Keep it without Spring Security and without anything the other
  examples show. `ExampleTransmitterApplicationTests` is the walk through its README section;
  change the two together.
- The client contains no SSF code, only configuration; keep it that way. A feature that needs
  code there is a feature the receiver starter is missing.
- The authorization server has one class of SSF code, `SecurityEvents`: when to publish which
  event about whom. That is application logic. Authentication of receivers, the signing key and
  the endpoints come from the starter (`SsfTransmitterAuthorizationServerAutoConfiguration`); if
  the example needs a bean for one of those, the starter is missing something.
- `SecurityEvents.sid` repeats how Spring Authorization Server derives the `sid` claim from the
  session identifier (`OAuth2AuthorizationCodeAuthenticationProvider.createHash`).
  `ExampleAuthorizationServerApplicationTests` compares the `sid` of a real ID token with the
  session of the event: when that test fails after an update of Spring Security, the derivation
  changed.
- `example-relay` (port 9004) is the one application with both starters: a receiver of the
  authorization server and a transmitter for the services behind it. Its `EventRelay` is its only
  SSF code. Its client `example-relay` is registered in the `application.yaml` of the
  authorization server, with a bcrypt hash of its secret. Its profile `keycloak` takes the place
  of `example-oidc-client` of the receiver examples (that client, port 8082): a change to that
  client in the realm export is a change here. `ExampleRelayApplicationTests` plays the identity
  provider with a `TestTransmitter` and a service with HTTP requests. If the two starters do not
  start together, a bean name or a path of theirs clashes: fix the transmitter starter, the
  receiver starter is published.
- `example-multi-tenant-transmitter` has no `easyssf.transmitter.*` configuration on purpose:
  the properties describe one transmitter. Its `TenantDirectory` is the `SsfTransmitterResolver`
  and the `SsfReceiverAuthenticator` bean, and every answer of it depends on the issuer. Keep it
  without Spring Security and without the authorization server, so that it shows tenants and
  nothing else. `ExampleMultiTenantTransmitterApplicationTests` is the walk through its README
  section; change the two together.
- The test of the authorization server is the other test of the examples. It starts the authorization server and plays the
  client over HTTP: client credentials, a stream, a login with the authorization code flow and
  PKCE, password change and logout, and polls the events. The client application has no test;
  after a change to either, run both and go through the README once.
- Changing the ports, the client identifier or the secret means changing both
  `application.yaml` files, the test and the README together. The authorization server stores
  the secret as a bcrypt hash: a new secret needs a new hash
  (`new BCryptPasswordEncoder().encode(...)`).
- Keep the client registration what a careful one looks like: hashed secret, PKCE required,
  exact redirect URIs, short access tokens. Readers copy it.
- Both applications name their session cookie; without that they log each other out on
  `localhost`.
- `example-wise-transmitter` (port 9005) shows the OpenID WISE profile, which is a draft: easyssf
  has no constants for its event types, and the example is how an application does without. The
  event types are in three places that have to agree, `application.yaml` (the family
  `wise` with its event types), `WiseEventType` (subject and required members) and
  `example-wise-transmitter.http` (a request for each): when the draft changes, change all three.
  `ExampleWiseTransmitterApplicationTests` publishes every event type and is the walk through the
  README section. Keep the event types out of `easyssf-core` until the profile is final.
