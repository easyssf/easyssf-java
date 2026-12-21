# easyssf-receiver-jdbc

The JDBC stores of the receiver in plain SQL, over the small `SsfJdbcOperations` interface that a
`DataSource` or a framework's template implements.

- The schema is `src/main/resources/org/easyssf/receiver/jdbc/schema.sql`, the current state for a
  fresh installation; it has to run on H2, PostgreSQL and MySQL unchanged. Every schema change also
  ships a migration script `migration/V<release>__<topic>.sql` (Flyway naming) and, for a new or
  renamed column, an entry in the table's `JdbcSsfSchema.*Upgrades` list so that `prepareTable` adds
  it where it may create tables (the entry names the column that is missing afterwards and the
  statement that makes it exist, an `ADD` or a `RENAME COLUMN`). Keep changes additive with defaults; `migrationScriptsLeadToTheCurrentSchema` checks
  that the scripts end at the current schema. Prefer standard SQL to dialect features; a result limit goes
  through `SsfJdbcOperations.query(sql, maxRows, ...)` (the driver's `setMaxRows`), not through
  `FETCH FIRST` or `LIMIT`.
- Identifier columns (`ISSUER`, `JTI`, `ID`) are compared exactly. `schema.sql` cannot say so in
  standard SQL, so `JdbcSsfSchema.exactIdentifierStatements` holds the statements MySQL and MariaDB
  need on top (`schema-mysql.sql`, `schema-mariadb.sql`, checked against it by a test), `prepareTable`
  runs them when it creates a table and leaves an existing one alone, and every store calls `requireExactIdentifiers` in its
  constructor. A new table with an identifier column gets all three, and a row for the probe in
  `comparesIdentifiersExactly`.
- Tests run on H2 in the normal build. `PostgresJdbcSsfStoresTests`, `MySqlJdbcSsfStoresTests` and
  `MariaDbJdbcSsfStoresTests` are tagged `database`, run in Testcontainers and are excluded by default:
  `./mvnw -pl easyssf-receiver-jdbc -Pdatabase-tests verify` (Docker). Run them when the SQL or the
  schema changes. All share `AbstractJdbcSsfStoresTests`; add store tests there.
  `AbstractJdbcSharedReceiversTests` (same four databases) runs two receivers against one
  `TestTransmitter` on shared stores: a SET handled by one instance and skipped by the others,
  acknowledgements handed over between instances, the race where one instance acknowledges a SET
  another is still handling, the at-least-once path (an instance dies after its handler and before
  `processed`, the lease hands the SET to the next one), an abandoned claim, and concurrent claims
  yielding exactly one `NEW`. Keep it the place for multi-instance scenarios.
- The module is an explicit Java module; test compilation adds `java.naming` because H2's data
  source implements a `javax.naming` interface (see `pom.xml`). Keep that if you touch the
  surefire or compiler configuration.
