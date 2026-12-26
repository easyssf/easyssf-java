# easyssf-receiver-jdbc

The JDBC stores of the receiver in plain SQL, over the small `SsfJdbcOperations` interface that a
`DataSource` or a framework's template implements.

- The schema is `src/main/resources/org/easyssf/receiver/jdbc/schema.sql`, the current state for a
  fresh installation; it has to run on H2, PostgreSQL and MySQL unchanged. The schema has versions:
  `JdbcSsfSchema.migrations` lists the migrations in their order (1 is the schema of 0.9.0), and
  `JdbcSsfSchema.migrate` applies the ones a database has not seen through `SsfJdbcMigrator` of
  `easyssf-core`, which notes them in `EASYSSF_SCHEMA_VERSION` as the component `receiver`. Every
  schema change is one more migration: a script `migration/V<n>__<topic>.sql` for the default
  prefix (and `V<n>__<topic>.<database>.sql` where the SQL differs), its name at the end of
  `JdbcSsfSchema.MIGRATIONS`, and the same change in `schema.sql`. The migrations are read from the
  scripts by `SsfJdbcScripts` of `easyssf-core`;
  `migrationsAreReadFromTheNumberedScriptsAndAreWhatTheStoresCreate` compares the first two with
  what the code of the stores creates. A migration that was released is never changed, which holds
  for the statements `createProcessedSetTable` and the other two return as well: they are
  migration 1. Give a script that takes long (an index on a large table, a rebuild) a line
  `-- patience: PT30M`. The scripts `V0_1_0` to `V0_4_0` and the `*Upgrades` lists are the way of
  tables older than 0.9.0 to the baseline and get no new entries. Prefer standard SQL to dialect
  features; a result limit goes through `SsfJdbcOperations.query(sql, maxRows, ...)` (the driver's
  `setMaxRows`), not through `FETCH FIRST` or `LIMIT`.
- Identifier columns (`ISSUER`, `JTI`, `ID`) are compared exactly. `schema.sql` cannot say so in
  standard SQL, so `JdbcSsfSchema.exactIdentifierStatements` holds the statements MySQL and MariaDB
  need on top (`schema-mysql.sql`, `schema-mariadb.sql`, checked against it by a test), `prepareTable`
  runs them when it creates a table and leaves an existing one alone, migration 2 runs them on every table, and every store calls `requireExactIdentifiers` in its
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
