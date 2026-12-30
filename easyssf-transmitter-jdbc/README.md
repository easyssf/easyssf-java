# easyssf-transmitter-jdbc

The stores of [`easyssf-transmitter`](../easyssf-transmitter) on a database, in plain SQL and
without a framework: the outbox with its lock, the streams and the subjects of the streams. Like the
transmitter it is a proof of concept and **not published**.

With these stores a transmitter survives a restart, several nodes share its streams and deliver
from one outbox, and an event is queued in the transaction of what caused it.

## Using it

```java
SsfJdbcOperations jdbc = new DataSourceSsfJdbcOperations(dataSource);
JdbcSsfTransmitterSchema.migrate(jdbc, "EASYSSF_");   // creates or updates the tables; or run the scripts with a migration tool

SsfTransmitter transmitter = SsfTransmitter.builder(settings, signer)
    .streamStore(new JdbcSsfStreamStore(jdbc))
    .subjectStore(new JdbcSsfStreamSubjectStore(jdbc))
    .outboxStore(new JdbcSsfOutboxStore(jdbc))
    .lock(new JdbcSsfTransmitterLock(jdbc))
    .build();
```

| Store | Table | Holds |
|---|---|---|
| `JdbcSsfOutboxStore` | `EASYSSF_OUTBOX` | The SETs that wait for delivery and what became of them |
| `JdbcSsfTransmitterLock` | `EASYSSF_LOCK` | Which node drains the pushed SETs right now, and which one changes the streams of a transmitter |
| `JdbcSsfStreamStore` | `EASYSSF_STREAM` | The streams: configuration and request as JSON, status, receiver, times, when the receiver was last seen, attributes |
| `JdbcSsfStreamSubjectStore` | `EASYSSF_STREAM_SUBJECT` | A row for every subject a stream follows or leaves out |
| `JdbcSsfReceiverRegistrationStore` | `EASYSSF_RECEIVER` | What the transmitter knows of each receiver, as JSON; no credentials |

The builder takes the last one with `receiverRegistrationStore(...)`.

## The schema

[`schema.sql`](src/main/resources/org/easyssf/transmitter/jdbc/schema.sql) is one script for
PostgreSQL, MySQL, MariaDB and H2. Oracle Database and Microsoft SQL Server name their types
differently and have a script each, with the same tables:
[`schema-oracle.sql`](src/main/resources/org/easyssf/transmitter/jdbc/schema-oracle.sql) and
[`schema-sqlserver.sql`](src/main/resources/org/easyssf/transmitter/jdbc/schema-sqlserver.sql).
The script is chosen by the name the JDBC driver reports; `statements(prefix, database)` gives its
statements. The table names start with `EASYSSF_`, or with a prefix every store is given.

### Versions of the schema

The schema has versions. Each change from one version to the next is a numbered script under
[`migration/`](src/main/resources/org/easyssf/transmitter/jdbc/migration): `V1__baseline.sql`,
`V2__...sql` and so on, named as Flyway names its scripts. Where the SQL of a change differs for a
database the script has a variant for it, `V2__....oracle.sql` (`h2`, `postgresql`, `mysql`,
`mariadb`, `oracle`, `sqlserver`).

| Version | Script | What it changes |
|---|---|---|
| 1 | `V1__baseline` | The tables as they were when the schema got its versions. |
| 2 | `V2__stream_generation` | `GENERATION` in the stream table: how often a stream was disabled, see [what a publication guarantees](../easyssf-transmitter/README.md#what-a-publication-guarantees). An installation with SQL of its own adds the column, a number that may be null; a stream without a value is of the first generation. |
| 3 | `V3__outbox_settled_index` | An index on `(KIND, STATUS, SETTLED_AT)` of the outbox, for the entries a drainer removes with every tick once they were settled long enough ago: without it the database reads every delivered entry of the kind to find them. An installation with SQL of its own creates the index. |
| 4 | `V4__outbox_issuer_index` | An index on `(KIND, ISSUER_KEY, STATUS, NEXT_ATTEMPT_AT)` of the outbox, for a transmitter among several in one database, one per tenant for instance. Such a transmitter counts and claims the entries of its own issuer, and every entry of the kind was read for that. An installation with SQL of its own creates the index. |

`JdbcSsfTransmitterSchema.migrate(jdbc, prefix)` brings a database to the schema of the release:
it creates the tables in a database that is new and applies the scripts a database has not seen,
in their order. It notes each in the table `EASYSSF_SCHEMA_VERSION` (component, version, description,
when it started and finished) as the component `transmitter`. A receiver in the same database keeps
its versions in the same table as `receiver`, and neither applies a migration of the other.
`migrate` is safe to call from every node on every start: when several start at once, one applies
a migration and the others wait for it.

- **A migration that fails stays noted as started.** Most databases do not undo a schema change
  when a later statement fails, so nothing is undone and nothing after it is applied. Every later
  start refuses and names the version, until somebody has looked at the tables, finished or undone
  the change, and removed its row from `EASYSSF_SCHEMA_VERSION` (or set its `FINISHED_AT`).
- **A migration that takes long**, an index on a large table for instance, sets how long the other
  nodes wait for it with a line `-- patience: PT30M` in its script. Otherwise they wait two
  minutes. The node that applies it is not held to that time.
- **A migration tool of the application** runs the same scripts, `schema*.sql` for a database that
  is new and the numbered ones after that, replacing `EASYSSF_` if it uses another prefix. Then
  nothing calls `migrate` and `EASYSSF_SCHEMA_VERSION` has no row of the transmitter; the tool keeps
  the versions.
  `JdbcSsfTransmitterSchema.mismatch(jdbc, prefix)` says whether tables the library versioned are
  where the release needs them, without changing anything.
- **Tables without a version table** are taken to be at version 1, the schema of
  `V1__baseline.sql`, and get what came after it. Tables that were made with a `schema*.sql` of a
  later release are further than that, and `migrate` cannot tell. Stay with the tool that made
  them.

To change the schema: add `V<n>__what_it_does.sql` (and variants where needed), add its name to
`MIGRATIONS` in `JdbcSsfTransmitterSchema`, and make the same change in the three `schema*.sql`. A
test applies all migrations and compares the result with the full script, on every database the
tests run on. A script that was released is never changed. The mechanism itself,
`SsfJdbcMigrator`, is in `easyssf-core` and knows nothing of these tables.

- **Keys are hashes.** Everything that is looked up is looked up by a `_KEY` column, the SHA-256 of
  what it stands for. An issuer is a URL of any length, a subject a JSON object, and the default
  collations of MySQL and MariaDB compare without regard to case, and a `jti` or a receiver name
  must not be compared that way. The readable columns next to the keys are for whoever looks at the
  tables.
- **Times are numbers.** Milliseconds since the epoch in the outbox, where entries are ordered by
  them; seconds for the streams.
- **`EASYSSF_STREAM.REQUEST` holds credentials.** What a receiver asked for includes the
  `authorization_header` the transmitter sends with its pushes. Protect the table like one that
  holds secrets.
- **`PAYLOAD` is `TEXT`,** which holds 64 KB on MySQL and MariaDB. A SET is far smaller unless an
  event carries a large document, a SCIM resource for instance. The transmitter makes no SET that
  is larger: `SsfTransmitterSettings.maxSetSize`, 65,535 bytes by default, refuses the event when
  it is published, on every database alike. An installation that raises that limit makes the
  column `MEDIUMTEXT` on MySQL and MariaDB.

## How the outbox works on a table

Every method of `JdbcSsfOutboxStore` is one statement, or a few that are each complete by
themselves. The store opens no transaction and holds no lock between two statements.

- **Queueing** is an insert that does nothing when the stream has an entry with that `jti` already.
  This is the one statement that differs between databases, see below.
- **Claiming** reads the due entries and takes each with an update that names what the row has to
  look like (`PENDING`, not claimed or the claim run out). Of two nodes that try the same row one
  succeeds.
- **Settling** (delivered, failed, put off, given up) is an update that names the token of the
  tick: a result for an entry that was taken over, held or discarded meanwhile changes nothing.
- **The lock** keeps two nodes from reading the due entries at the same instant, and that keeps
  the SETs of a stream with one node at a time. It is a row with a holder and a time; a node
  that dies leaves it when the time is over. The nodes compare that time with their own clocks,
  which have to agree to within a fraction of the lease (five minutes by default). The same table
  holds a second lock per transmitter, under which a stream is created, changed and deleted, so
  that the rules for the streams of a receiver hold when two nodes are asked at the same instant.
- **A deadlock** that the database ends by refusing one of the statements (SQLSTATE class `40`,
  `61000` on Oracle Database) makes the store run that statement again, up to five times. Every
  statement that records what became of an entry is safe to repeat, as it names the state the row
  has to be in. Without that a delivery that was made would not be recorded and the SET pushed
  again.

### Several nodes that deliver at the same time

With the lock one node delivers at a time, which is simple and enough for a moderate number of
SETs. `SsfOutboxSettings.builder(SsfOutboxKinds.PUSH).parallel(true)` lets every node deliver,
each to streams of its own, and takes no lock. A node then claims in rounds. In a round it takes
the oldest due SET of every stream that has nothing under way, in one statement that passes over
the rows another node is taking right now:

```sql
UPDATE EASYSSF_OUTBOX SET CLAIM_TOKEN = ?, CLAIMED_UNTIL = ?
 WHERE ID IN (SELECT o.ID FROM EASYSSF_OUTBOX o WHERE ... ORDER BY o.CREATED_AT, o.ID
              LIMIT 100 FOR UPDATE OF o SKIP LOCKED)
```

PostgreSQL and SQL Server do this. On another database the store reads the candidates and takes
them one by one, which is as safe but wastes work when many nodes go for the same SETs.

MySQL and MariaDB have `SKIP LOCKED` and claim in two steps all the same. To find the oldest SET
of each stream, the statement reads other rows of that stream, and InnoDB locks the rows an update
reads. Claims that ran at the same time ended in deadlocks with each other and with the
statements that record a delivery (seen on MariaDB 11.8 with eight nodes).

A stream is with one node at a time, because only its oldest SET can be claimed, and no other SET
of the stream while that one is under way. One case would escape that: when a SET that was put off
becomes due at the moment another SET of its stream is being claimed elsewhere, each of the two
nodes sees a different oldest SET and neither sees the claim of the other. So a node looks once
more when its claim is stored, and gives back what it took of any stream that another node also
holds a SET of. Of two claims the one that was
stored later always sees the other; if both see each other, both give back, and the stream is
claimed with the next round. That is one more read for every round of claims.

### The transaction of the application

`DataSourceSsfJdbcOperations` takes a connection for every statement. With a plain `DataSource`
that is a transaction per statement: an event is queued when `publish` returns, whatever happens
to the transaction around it. To queue the event **if and only if** the change that caused it was
stored, give the stores an `SsfJdbcOperations` that runs on the connection of that transaction: a
`DataSource` that is aware of transactions (JTA, or Spring's `TransactionAwareDataSourceProxy`),
or an implementation over the template of a framework. Then `publish` inside a transaction writes
the outbox rows in it, and the push happens after the commit, when the next tick finds them.

Only queueing is meant to take part in such a transaction. The drainer runs on threads of its own.

While such a transaction is open, the SET it queued is a row other statements may have to wait
for. Which statements wait depends on the database, and they go on when the transaction ends:

| Database | The drainer, a poll, the counts | Changing the status of a stream |
|---|---|---|
| PostgreSQL, Oracle Database | do not wait | does not wait |
| MySQL, MariaDB | do not wait | waits, if the SET is for that stream |
| SQL Server | do not wait, except for nodes that deliver at the same time | waits, for any stream |

- **SQL Server**, with its default isolation, makes a query wait for every row another transaction
  has written and not committed, so one open transaction that queued a SET would stop the delivery
  of all streams. The queries that look through the outbox therefore pass over locked rows there
  (`WITH (READCOMMITTEDLOCK, READPAST)`): the entries a drainer takes, what a poll hands out and
  the counts. A row another statement of the stores is changing at that instant is passed over
  too, and is found with the next look. `SsfJdbcDialect.sqlServer(false)` is the dialect without
  the hints.
- **Nodes that deliver at the same time** on SQL Server (`parallel(true)`) still wait, if the SET
  is for a stream that has other SETs waiting. To claim, a node has to know whether a stream has
  an older SET or one under way, and passing over a row there would take a stream for free while
  its SET is being claimed. To keep that from waiting as well, turn `READ_COMMITTED_SNAPSHOT` on
  for the database (`ALTER DATABASE ... SET READ_COMMITTED_SNAPSHOT ON`; Azure SQL has it on).
  The hints do no harm then.
- **Changing the status of a stream** holds, releases or drops what waits for it, with a statement
  that goes through the entries of the stream. That is the one statement that waits on MySQL and
  MariaDB too.
- **Keep the transaction that publishes short.** A statement that waits longer than the database
  allows (`innodb_lock_wait_timeout`, 50 seconds by default; the lock timeout of the connection on
  SQL Server) fails: a tick of the drainer is then tried again with the next one, and a request
  that changes a stream is answered with an error.

### Other databases

`SsfJdbcDialect` has the two statements that differ between databases. The claim with
`SKIP LOCKED` above is optional: a dialect without it makes the store claim in two steps. The
other is the insert that does nothing when the row is there already. Most databases need nothing
special for it: they refuse a duplicate and undo that one statement, which the stores take for
"there already". That is the `STANDARD` dialect, a plain `INSERT`. PostgreSQL gives up the whole
transaction of the caller on a refused statement, so it gets `ON CONFLICT DO NOTHING`. The dialect
is chosen by the name the JDBC driver reports. An application that needs another one implements
the interface and passes it to the constructors of the stores, or declares it as a bean with the
Spring Boot starter.

MySQL and MariaDB use the plain `INSERT` on purpose. Their `INSERT IGNORE` ignores more than
duplicates: it cuts off a value that does not fit its column, stores it and only warns, and a SET
that is cut off must not be stored.

| Database | Schema | Insert | Claim for nodes that deliver at the same time | Tested |
|---|---|---|---|---|
| PostgreSQL | `schema.sql` | `ON CONFLICT DO NOTHING` | `FOR UPDATE SKIP LOCKED` | with `-Pdatabase-tests`, 18.4 |
| MySQL, MariaDB | `schema.sql` | plain | in two steps | with `-Pdatabase-tests`, 8.4 and 11.8 |
| H2 | `schema.sql` | plain | in two steps | with every build |
| Oracle Database | `schema-oracle.sql` | plain | in two steps | by hand, Free 23ai |
| Microsoft SQL Server | `schema-sqlserver.sql` | plain | `UPDLOCK, READPAST` | by hand, 2022 |

On Oracle Database there is no update that passes over locked rows in one statement, so nodes that
deliver at the same time claim in two steps there. On SQL Server the columns are `NVARCHAR` and
`NCHAR`: `VARCHAR` holds the characters of one code page, and the JDBC driver sends text as
Unicode, so a `VARCHAR` key would be converted for it on every lookup.

### The statements by name

No store has SQL of its own. Every statement is a method of `SsfTransmitterJdbcStatements` with
the statement of the library as its default: `outboxSelectDue`, `outboxClaim`, `streamUpdate`,
`lockAcquire` and some fifty more. An installation that needs another statement overrides its
method, for a hint to the optimizer, another way to lock, or a table that is partitioned:

```java
SsfTransmitterJdbcStatements statements = new SsfTransmitterJdbcStatements() {
    @Override
    public String outboxSelectPending() {
        return "SELECT /*+ INDEX(o EASYSSF_OUTBOX_PENDING) */ ... ";
    }
};
new JdbcSsfOutboxStore(jdbc, statements, InstantSource.system());
```

Each method documents what a statement of your own has to keep:

- the parameters in their order, as the stores bind them by position;
- the names of the columns a query returns, as the stores read rows by them;
- the conditions of an update, as the stores tell by the number of changed rows whether they won
  against another node.

The dialect and the statements belong together. The statements ask `dialect()` for the two that
differ between databases, and a dialect hands out its statements with `statements(tablePrefix)`.
A store that is given a dialect calls that method. A dialect of an installation overrides that
method to bring statements of its own, so that one object decides the SQL. With the Spring Boot
starter a `SsfTransmitterJdbcStatements` bean is used as it is; without one the stores get what the
`SsfJdbcDialect` hands out.

### Without the drainer

`SsfOutboxSetDelivery.builder(streamStore).store(outboxStore).pushDrainerEnabled(false)` writes the
pushed SETs into the table and pushes nothing. Something else carries them on: change data capture
that reads `EASYSSF_OUTBOX` into a topic, for example.

## Tests

```sh
./mvnw -o -pl easyssf-transmitter-jdbc -am test                    # on H2
./mvnw -o -pl easyssf-transmitter-jdbc -am -Pdatabase-tests test   # PostgreSQL, MySQL, MariaDB; needs Docker
```

### Oracle Database and SQL Server

The tests do not start these two, and they are not part of any build, the CI included: running
them means accepting a license, and that is for whoever runs them to do. The tests named after them
connect to a database that runs already and are skipped unless they are told where it is. Their
JDBC drivers are test dependencies of the profile `external-database-tests` alone; no other build
resolves them and no artifact contains them.

```sh
# a database each, to throw away afterwards; any other installation does as well
docker run -d --name easyssf-test-oracle -p 15210:1521 -e ORACLE_PASSWORD=secret \
  -e APP_USER=easyssf -e APP_USER_PASSWORD=easyssf gvenzl/oracle-free:23-slim-faststart
docker run -d --name easyssf-test-mssql -p 14330:1433 -e ACCEPT_EULA=Y \
  -e 'MSSQL_SA_PASSWORD=Easyssf-Test-123' mcr.microsoft.com/mssql/server:2022-latest

./mvnw -pl easyssf-transmitter-jdbc -Pexternal-database-tests test \
  -Deasyssf.test.oracle.url=jdbc:oracle:thin:@localhost:15210/FREEPDB1 \
  -Deasyssf.test.oracle.user=easyssf -Deasyssf.test.oracle.password=easyssf \
  '-Deasyssf.test.sqlserver.url=jdbc:sqlserver://localhost:14330;encrypt=true;trustServerCertificate=true' \
  -Deasyssf.test.sqlserver.user=sa -Deasyssf.test.sqlserver.password=Easyssf-Test-123

docker rm -f easyssf-test-oracle easyssf-test-mssql
```

The stores of the receiver are tested the same way, on the same two databases and with the same
system properties: `./mvnw -pl easyssf-receiver-jdbc -Pexternal-database-tests test ...`.

`ACCEPT_EULA=Y` accepts the license of Microsoft for the container; read it before you type it.
The tests drop and create the tables `EASYSSF_*` and `APP_*` of the transmitter in the schema of
the user they are given: point them at a database that is for this.

### How the databases plan the statements

`OutboxQueryPlanTests` loads an outbox as a busy transmitter has it, 200000 entries for 400 streams
by default, most of them delivered and kept for a while, and asks PostgreSQL, MySQL and MariaDB
how they run the statements of a drainer. It fails if one of the statements a tick runs reads the
whole table, and writes the plans and how long each statement took to
`target/outbox-query-plans-<database>.txt`. The times are for a person to compare on one machine;
nothing is asserted about them. No build runs it:

```sh
./mvnw -pl easyssf-transmitter-jdbc -Pdatabase-performance-tests test   # needs Docker, a few minutes
./mvnw -pl easyssf-transmitter-jdbc -Pdatabase-performance-tests test -Deasyssf.test.outbox.entries=1000000
```

Run it when a statement of the outbox or one of its indexes changes. It is how the index of
schema version 3 was found. It also showed that the statement for the streams another node
delivers to had to say that it means the entries that wait.

### What the tests are

- `JdbcSsfOutboxStoreTests` extends `SsfOutboxStoreContract` of `easyssf-transmitter`, which
  holds what every outbox store has to do, and adds what a table brings: identifiers that differ in case only, an
  issuer of any length, an error longer than its column, and the lock.
- `SsfOutboxStoreContract` has six drainers claim at the same time and checks that no stream is
  ever with two of them and every SET is delivered once. On PostgreSQL and SQL Server that is the test of
  the statement that passes over locked rows, on the other databases of the claim in two steps.
- `JdbcSsfStreamStoresTests`: streams, subjects, receivers and the schema.
- `JdbcSsfTransmitterTests`: a transmitter on the stores, across a restart and with a second node.
- The classes named after a database run the same tests there.
