# easyssf-core

The vocabulary of SSF, shared by receivers and, later, transmitters. Depends on the JDK only;
keep it that way.

- Everything here is an immutable value object or a constants holder. Records copy their
  collections in the compact constructor (`SsfCollections.copyOf`) and keep the raw claims as
  received next to the typed accessors (`SsfSubject.raw()`, `SsfSubjectIdentifier.claims()`), so
  nothing a transmitter sends is lost.
- `SsfEventTypes` holds the event type URIs of SSF, CAEP, RISC and SCIM Events and their aliases.
  `SsfSubjectIdentifier` knows the formats of RFC 9493 and `scim` by name and represents unknown
  ones unchanged. `SsfSubjectIdentifiers` builds identifiers for tests and stream requests.
- `org.easyssf.core.scim` is what is *in* a SCIM Event SET (subject, operation, typed payload).
  Behaviour against a SCIM service provider does not belong here; it would be a module of its own.
  `org.easyssf.core.caep` and `org.easyssf.core.risc` do the same for CAEP and RISC: a kind enum
  with `OTHER` for an unknown event type of the namespace, and a record with an accessor per
  claim the specification defines, each returning `null` when absent. A new event of a
  specification gets a constant and alias in `SsfEventTypes`, a kind, accessors for its claims and
  an `onXxx` method in the receiver's handler.
- `module-info.java` exports every package; add the line for a new one.
- `org.easyssf.core.jdbc` is not vocabulary: it is what the JDBC stores of receivers and
  transmitters run their SQL through (`SsfJdbcOperations` and its types), bring their schema up to
  date with (`SsfJdbcMigrator`, `SsfJdbcScripts`) and make keys with (`SsfJdbcKeys`), here because
  core is the module both sides share. It is the
  only package that needs `java.sql`, which the module names as `requires static transitive`.
  Nothing else in core may use it, and no store or SQL belongs here.
- `SsfSettings` is what an application settles once for the receiver and the transmitter in it
  (event families and aliases so far). A setting both sides share goes there, with a value of
  `SsfSettingsException.Setting` when it can be refused; the `SsfProperties` of both Spring Boot
  autoconfigure modules map onto it and need the same property each.
- Tests: `SsfValueObjectsTests` checks immutability of the records, each type has `<Type>Tests`.
- An event of any family implements `SsfEvent` (type, alias, payload, `initiator()`). The
  families are packages next to `org.easyssf.core.event`, as in the receiver: `caep`, `risc`
  and `scim`; the two events about a stream itself are `SsfStreamEvent` in `stream`.
  `SsfGenericEvent` is for types without a model here. A new family gets a package of its own
  below `org.easyssf.core`, a record that implements `SsfEvent`
  with lenient accessors, and `in(SsfEventToken)`; not a class per event type.
