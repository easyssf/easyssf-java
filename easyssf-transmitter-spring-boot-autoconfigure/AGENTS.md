# easyssf-transmitter-spring-boot-autoconfigure

The Spring Boot integration of the transmitter: properties, auto-configurations, the endpoints in
Spring MVC and their security filter chain. A proof of concept like `easyssf-transmitter`, not
published. The conventions are the ones of `../easyssf-receiver-spring-boot-autoconfigure`; what
differs:

- Properties live in `SsfTransmitterProperties` (`easyssf.transmitter.*`) and describe **one**
  transmitter. A new property gets a javadoc sentence, a default that matches
  `SsfTransmitterSettings`, and a row in the settings page of the starter
  (`../doc/transmitter-settings.md`), under the heading it belongs to.
- Several transmitters (tenants) are beans of the application, not properties: every
  `SsfTransmitter` bean ends up in the `SsfTransmitters` bean, and a `SsfTransmitterResolver` bean
  replaces that. Do not add `easyssf.transmitter.transmitters.<name>.*` without an issue.
- No path is configured. `SsfTransmitterMvcEndpoints.matches` asks the library whether a URL
  names an endpoint of a known transmitter; the route and the security filter chain both use it.
  New endpoints go into `SsfTransmitterEndpoints` of the library, not into this module.
- `SsfTransmitterAuthorizationServerAutoConfiguration` is for an application that is a Spring
  Authorization Server (optional dependency): its clients are the receivers
  (`AuthorizationServerSsfReceiverAuthenticator`: scopes to access, client credentials only,
  tokens bound to a certificate or to a key with DPoP) and its key signs. A token whose `cnf` it
  does not understand is refused; keep it failing closed. It comes before
  `SsfTransmitterAutoConfiguration` and after the auto-configurations of Spring Boot for the
  authorization server, by name. The example in `../easyssf-transmitter-spring-boot-examples`
  is its integration test.
- The default `SsfReceiverAuthenticator` is put together from the receivers with a fixed token
  and every `SsfReceiverAuthenticatorContribution` bean; the auto-configurations for the
  authorization server and for clients of other issuers (`SsfTransmitterOAuth2AutoConfiguration`)
  each contribute one. What is the same for every access token (scopes, client credentials only,
  `cnf`) is in `AccessTokenSsfReceiverAuthenticator`; a new source of tokens extends it. That
  class and the authenticators for other issuers are in `easyssf-transmitter`
  (`org.easyssf.transmitter.auth.oauth2`), without a Spring type, so that another framework uses
  them as they are; what is Spring's is handed to them: `JwtDecoderSsfAccessTokenVerifier` and
  `SpringSsfDpopProofVerifier` in `oauth2` here. Logic that is not Spring's goes there, not here.
  Settings for all of them are at `easyssf.transmitter.oauth2.*`.
- A receiver under `easyssf.transmitter.receivers.<name>` becomes an `SsfReceiverRegistration`
  in the `SsfReceiverRegistrationStore` bean, for the one transmitter of the application. A new
  setting of a receiver is a member of the registration first, then a property that sets it.
- Protocol behaviour stays in `easyssf-transmitter`. This module reads the request, hands it over
  and writes the response.
- Tests use `ApplicationContextRunner` (`SsfTransmitterAutoConfigurationTests`) and a started
  application called over HTTP (`SsfTransmitterEndpointsIntegrationTests`). Nothing mocks.
- `SsfProperties` (`easyssf.*`) holds what is the same for a receiver and a transmitter of one
  application and maps onto `SsfSettings` of `easyssf-core`. The other autoconfigure module has
  a class of the same name with the same properties, as neither depends on the other: change
  both, and the settings pages of both starters (`../doc/receiver-settings.md`,
  `../doc/transmitter-settings.md`).
