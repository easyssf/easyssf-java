# Concepts

The ideas behind the OpenID Shared Signals Framework (SSF), as far as you need them to use
easyssf. If you know SSF, skip this page and go to the [receiver](receiver.md) or the
[transmitter](transmitter.md).

## The problem SSF solves

An application that logs users in through an identity provider learns about the user once, at
login. What happens afterwards it does not see: the user is disabled, changes the password, logs
out everywhere, or the device stops being compliant. The application goes on trusting its own
session and the tokens it was given until they expire.

SSF closes that gap. The party that knows about the change tells the parties that rely on it, as
it happens, in a format both understand.

## Transmitter and receiver

- The **transmitter** knows what happened and sends events. Typically that is an identity
  provider, but any system that owns security-relevant state can be one: a device management
  system, a risk engine, a provisioning system.
- The **receiver** gets the events and acts on them. Typically that is an application or a
  resource server that relies on the transmitter.

One application can be both, for example one that receives events from an identity provider and
passes them on to its own services.

A transmitter is identified by its **issuer**, an `https` URL. It publishes a metadata document
at `/.well-known/ssf-configuration` that says where its endpoints and keys are and which delivery
methods it supports. A receiver needs only the issuer to find everything else.

The picture below shows who talks to whom. An arrow is a request and points from the party that
makes it to the party that answers.

![Who talks to whom: the receiver gets an access token, reads the metadata and keys, manages its stream and polls; the transmitter pushes](img/ssf-overview.svg)

*Figure 1: Who talks to whom in SSF.*

A stream is delivered either by push or by poll, not both. The access token and the stream
management requests are not needed when an administrator creates the stream at the transmitter and
the receiver is pushed to.

## Events and SETs

An event says that something happened to a subject. It travels as a **Security Event Token**
(SET, RFC 8417), which is a signed JWT. The claims that matter:

| Claim | Means |
|---|---|
| `iss` | the issuer of the transmitter that sent it |
| `aud` | the receiver it is for |
| `jti` | its identifier, unique for the transmitter |
| `iat` | when it was issued |
| `sub_id` | the subject the event is about |
| `events` | the event, by its type, with the details as its payload |
| `txn` | optional: links SETs that belong to the same occurrence |

A SET usually carries one event. Because it is signed, the receiver can check that it really comes
from the transmitter, with the keys the transmitter publishes as a JWK Set.

## Event types and families

An event type is identified by a URI, for example
`https://schemas.openid.net/secevent/caep/event-type/session-revoked`. Event types come in
families, each defined by its own specification:

| Family | Specification | Examples |
|---|---|---|
| CAEP | Continuous Access Evaluation Profile | session revoked, credential change, assurance level change, device compliance change |
| RISC | Risk Incident Sharing and Coordination | account disabled, account purged, credential compromise |
| SCIM | SCIM Events, RFC 9967 | a user was created, changed, deactivated or deleted |
| SSF | the framework itself | verification, stream updated |

Because the URIs are long, easyssf gives each event type an **alias** made of the family and the
event name: `CaepSessionRevoked`, `RiscAccountDisabled`, `ScimProvCreateFull`. Aliases are a
convenience of easyssf and never appear in a SET. You can use either form wherever an event type
is named, and you can register event types and families of your own, see
[Handling events yourself](../README.md#handling-events-yourself).

## Subjects

The subject is who or what the event is about. SSF does not prescribe one way to name it, because
transmitter and receiver do not always share an identifier. A subject is given in one of several
**formats** (RFC 9493):

| Format | Identifies the subject by |
|---|---|
| `iss_sub` | an issuer and the subject at that issuer, as in an ID token |
| `email` | an email address |
| `opaque` | an identifier only the two parties understand, such as a session id |
| `phone_number`, `account`, `did`, `uri` | a phone number, an `acct:` URI, a decentralized identifier, any URI |
| `aliases` | several identifiers for the same subject |
| `scim` | a SCIM resource (RFC 9967) |

A **complex subject** combines several of these under named members, for instance a `user` and a
`session`, or a `user` and a `device`. That is how an event says "this session of this user"
rather than "this user".

## Streams

A **stream** is the standing agreement between one transmitter and one receiver. It says:

- which event types the receiver wants, and which of them the transmitter will deliver;
- how the events are delivered, and where to;
- which subjects the stream covers.

A stream is created either at the transmitter by an administrator, or by the receiver through the
transmitter's **stream management API**. Through the same API a receiver can read and change its
stream, add and remove subjects, and ask for a verification event.

A stream has a **status**:

| Status | Events are |
|---|---|
| `enabled` | delivered |
| `paused` | held back; the transmitter should keep them and deliver them when the stream is enabled again |
| `disabled` | not delivered and not kept |

Which subjects a stream covers depends on the transmitter's default. With `ALL` a stream gets the
events of every subject the receiver did not remove; with `NONE` only of those the receiver
added.

## Delivery: push and poll

There are two ways to get a SET from the transmitter to the receiver.

| | Push (RFC 8935) | Poll (RFC 8936) |
|---|---|---|
| Who opens the connection | the transmitter | the receiver |
| How | one HTTP `POST` per SET to an endpoint of the receiver | the receiver asks the transmitter for the SETs that wait |
| Confirmation | the HTTP response | the receiver acknowledges SETs with its next request |
| Fits when | the transmitter can reach the receiver | the receiver is behind a firewall |

In both cases the receiver tells the transmitter what became of a SET: accepted, or refused with
an error code such as `invalid_request` or `invalid_key`. A transmitter delivers a SET again that
was not confirmed. So delivery is **at least once**, and a receiver may see the same SET twice.
It recognises it by its `jti`.

## Verification, in two senses

The word is used for two different things:

- **Verifying a SET** is what a receiver does with every SET: it checks the signature and the
  claims before any handler sees the event.
- A **verification event** is a test event a receiver asks the transmitter to send through the
  stream, to see that delivery works end to end. It carries a `state` value the receiver chose.

## Who may do what

Two directions need authentication, and they are separate:

- **Receiver to transmitter.** Managing a stream and polling are requests of the receiver, which
  authenticates with an access token, usually obtained with the OAuth 2.0 client credentials
  grant. The scopes `ssf.read` and `ssf.manage` say what it may do.
- **Transmitter to receiver.** A push is a request of the transmitter. The receiver names an
  `Authorization` header value when the stream is created, and the transmitter sends it with
  every push.

The signature of a SET is a third thing: it proves who sent the SET. It does not prove that the
sender is responsible for the subject, which is why a receiver with several transmitters has to
know which issuers each of them speaks for.

## What a receiver does with an event

That is up to the receiver, and SSF deliberately does not say. Typical reactions:

- end a session, or all sessions of a user;
- reject access tokens that were issued for a session that no longer exists;
- ask the user to authenticate again;
- create, update or disable a local copy of a user (SCIM Events).

easyssf brings the first two as ready parts, see [the receiver](receiver.md).

## The components of easyssf

How easyssf implements the two sides. The names are the main types; each can be replaced by an
implementation of your own. The [receiver](receiver.md) and the [transmitter](transmitter.md) pages
explain them. In both pictures the highlighted box is where to look first: the outbox, which is
what makes delivery reliable, and the event handler, which is your code.

**The transmitter side**, `easyssf-transmitter`:

![Components of the transmitter: publish, signer, outbox, drainer and poll service, and the endpoints with authenticator and stream stores](img/ssf-transmitter-components.svg)

*Figure 2: Components of the transmitter.*

**The receiver side**, `easyssf-receiver`:

![Components of the receiver: push handler and poller, the processor with verifier, dedup store and event handlers, and the stream registrar with the token provider](img/ssf-receiver-components.svg)

*Figure 3: Components of the receiver.*

Both sides build on `easyssf-core`, which has the types they share: SETs, subjects, event types,
stream configuration and transmitter metadata. The stores, drawn in grey, are in memory by
default and have JDBC implementations in `easyssf-receiver-jdbc` and `easyssf-transmitter-jdbc`.
The Spring Boot starters create and connect these parts from configuration.

## The specifications

| Specification | Covers |
|---|---|
| [OpenID Shared Signals Framework 1.0](https://openid.net/specs/openid-sharedsignals-framework-1_0.html) | transmitter metadata, streams, stream management, subjects, verification |
| [OpenID CAEP 1.0](https://openid.net/specs/openid-caep-1_0.html) | the CAEP event types |
| [OpenID RISC Profile 1.0](https://openid.net/specs/openid-risc-1_0.html) | the RISC event types |
| [RFC 8417](https://www.rfc-editor.org/rfc/rfc8417) | Security Event Token |
| [RFC 8935](https://www.rfc-editor.org/rfc/rfc8935), [RFC 8936](https://www.rfc-editor.org/rfc/rfc8936) | push and poll delivery |
| [RFC 9493](https://www.rfc-editor.org/rfc/rfc9493) | subject identifier formats |
| [RFC 9967](https://www.rfc-editor.org/rfc/rfc9967) | SCIM Events |

## Where to go next

- [The receiver](receiver.md) and [its settings](receiver-settings.md)
- [The transmitter](transmitter.md) and [its settings](transmitter-settings.md)
- The [README](../README.md) for getting started
