package org.easyssf.transmitter.jdbc;

import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.easyssf.core.jdbc.SsfJdbcRowMapper;
import org.easyssf.transmitter.outbox.SsfOutboxEntry;
import org.easyssf.transmitter.outbox.SsfOutboxKinds;
import org.easyssf.transmitter.outbox.SsfOutboxOwner;
import org.easyssf.transmitter.stream.SsfStreamSubjectStore;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * The statements of the stores by name, and what an installation makes of them.
 */
class SsfTransmitterJdbcStatementsTests {

    private static final String ISSUER = "https://transmitter.example";

    private static final SsfOutboxOwner ALICE = new SsfOutboxOwner(SsfOutboxKinds.POLL, ISSUER, "alice");

    /**
     * Notes the SQL the stores run.
     */
    private static final class Recording implements SsfJdbcOperations {

        private final SsfJdbcOperations jdbc;

        private final List<String> statements = new ArrayList<>();

        private Recording(SsfJdbcOperations jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public int update(String sql, Object... args) {
            this.statements.add(sql);
            return this.jdbc.update(sql, args);
        }

        @Override
        public <T> List<T> query(String sql, SsfJdbcRowMapper<T> mapper, Object... args) {
            this.statements.add(sql);
            return this.jdbc.query(sql, mapper, args);
        }

        @Override
        public <T> List<T> query(String sql, int maxRows, SsfJdbcRowMapper<T> mapper, Object... args) {
            this.statements.add(sql);
            return this.jdbc.query(sql, maxRows, mapper, args);
        }

        @Override
        public void execute(String sql) {
            this.jdbc.execute(sql);
        }

        @Override
        public boolean tableExists(String table) {
            return this.jdbc.tableExists(table);
        }

    }

    @Test
    void prefixThatIsNoNameIsRefusedBeforeAnyStatementIsMade() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfTransmitterJdbcStatements.of(SsfJdbcDialect.STANDARD, "X; DROP TABLE Y"));
        assertThatIllegalArgumentException().isThrownBy(() -> SsfJdbcDialect.POSTGRESQL.statements("no prefix"));
    }

    @Test
    void statementsAskTheDialectForWhatDiffersBetweenDatabases() {
        SsfTransmitterJdbcStatements plain = SsfJdbcDialect.STANDARD.statements("APP_");
        assertThat(plain.outboxInsert()).startsWith("INSERT INTO APP_OUTBOX (ID, KIND,").doesNotContain("CONFLICT");
        // no claim in one statement: the store claims in two steps
        assertThat(plain.outboxClaimHeads(false, 0, 10)).isNull();

        SsfTransmitterJdbcStatements postgres = SsfJdbcDialect.POSTGRESQL.statements("APP_");
        assertThat(postgres.dialect()).isSameAs(SsfJdbcDialect.POSTGRESQL);
        assertThat(postgres.outboxInsert()).endsWith("ON CONFLICT (DEDUP_KEY) DO NOTHING");
        assertThat(postgres.streamInsert()).endsWith("ON CONFLICT (ISSUER_KEY, STREAM_ID) DO NOTHING");
        assertThat(postgres.lockInsert()).startsWith("INSERT INTO APP_LOCK")
            .endsWith("ON CONFLICT (NAME_KEY) DO NOTHING");
        assertThat(postgres.outboxClaimHeads(true, 2, 10)).startsWith("UPDATE APP_OUTBOX SET CLAIM_TOKEN = ?")
            .contains(postgres.outboxSelectHeads(true, 2))
            .endsWith("LIMIT 10 FOR UPDATE OF o SKIP LOCKED)");
    }

    @Test
    void busyOwnersAreLookedUpAmongPendingEntriesOnly() {
        // An index on the kind alone passes the check for a full table scan but
        // still reads every delivered entry of the kind on every tick.
        SsfTransmitterJdbcStatements sql = SsfTransmitterJdbcStatements.of(SsfJdbcDialect.STANDARD, "EASYSSF_");
        assertThat(sql.outboxSelectBusyOwners()).contains("STATUS = 'PENDING'");
    }

    @Test
    void statementHasAPlaceholderForEveryParameterItNames() {
        SsfTransmitterJdbcStatements sql = SsfTransmitterJdbcStatements.of(SsfJdbcDialect.STANDARD, "EASYSSF_");
        assertThat(placeholders(sql.outboxInsert())).isEqualTo(SsfTransmitterJdbcStatements.OUTBOX_COLUMNS.size());
        assertThat(placeholders(sql.streamInsert())).isEqualTo(SsfTransmitterJdbcStatements.STREAM_COLUMNS.size());
        assertThat(placeholders(sql.outboxSelectDue(false))).isEqualTo(3);
        assertThat(placeholders(sql.outboxSelectDue(true))).isEqualTo(4);
        assertThat(placeholders(sql.outboxSelectHeads(true, 3))).isEqualTo(3 + 1 + 3 + 2);
        assertThat(placeholders(sql.outboxMarkDelivered())).isEqualTo(3);
        assertThat(placeholders(sql.outboxMarkDeadLetter())).isEqualTo(6);
        assertThat(placeholders(sql.outboxExpire())).isEqualTo(5);
        assertThat(placeholders(sql.outboxReject())).isEqualTo(4);
        assertThat(placeholders(sql.outboxPurge(true))).isEqualTo(4);
        // delivered or given up: kept from when it was settled
        assertThat(sql.outboxPurge(false)).contains("SETTLED_AT < ?").doesNotContain("CREATED_AT");
        assertThat(placeholders(sql.subjectSelectStreams(5))).isEqualTo(2 + 5);
    }

    @Test
    void storesRunTheStatementsOfTheInstallation() {
        Recording jdbc = new Recording(TestDatabase.H2.withTables());
        SsfTransmitterJdbcStatements statements = new SsfTransmitterJdbcStatements() {

            @Override
            public String outboxSelectPending() {
                return SsfTransmitterJdbcStatements.super.outboxSelectPending() + " /* app */";
            }

            @Override
            public String subjectSelectStreams(int subjects) {
                return SsfTransmitterJdbcStatements.super.subjectSelectStreams(subjects) + " /* app */";
            }

        };
        JdbcSsfOutboxStore outbox = new JdbcSsfOutboxStore(jdbc, statements, InstantSource.system());
        outbox.enqueue(SsfOutboxEntry.builder(ALICE, "jti-1", "event", "set").build());
        // the statement of the installation, and it does what the store asked for
        assertThat(outbox.findPending(ALICE, 10)).hasSize(1);
        assertThat(jdbc.statements)
            .anyMatch((sql) -> sql.contains("STATUS = 'PENDING' ORDER BY CREATED_AT, ID /* app */"));

        JdbcSsfStreamSubjectStore subjects = new JdbcSsfStreamSubjectStore(jdbc, statements);
        Map<String, Object> subject = Map.of("format", "email", "email", "alice@example.com");
        subjects.register(ISSUER, "stream-1", subject, SsfStreamSubjectStore.Kind.FOLLOWED);
        assertThat(subjects.findStreams(ISSUER, List.of(subject), SsfStreamSubjectStore.Kind.FOLLOWED))
            .containsExactly("stream-1");
        assertThat(jdbc.statements).anyMatch((sql) -> sql.endsWith("SUBJECT_KEY IN (?) /* app */"));
    }

    @Test
    void dialectOfAnInstallationBringsItsStatements() {
        Recording jdbc = new Recording(TestDatabase.H2.withTables());
        SsfJdbcDialect dialect = new SsfJdbcDialect() {

            @Override
            public String insertIgnoringDuplicates(String table, List<String> columns, List<String> keyColumns) {
                return SsfJdbcDialect.STANDARD.insertIgnoringDuplicates(table, columns, keyColumns);
            }

            @Override
            public SsfTransmitterJdbcStatements statements(String tablePrefix) {
                SsfJdbcDialect dialect = this;
                return new SsfTransmitterJdbcStatements() {

                    @Override
                    public SsfJdbcDialect dialect() {
                        return dialect;
                    }

                    @Override
                    public String tablePrefix() {
                        return tablePrefix;
                    }

                    @Override
                    public String outboxSelectById() {
                        return SsfTransmitterJdbcStatements.super.outboxSelectById() + " /* dialect */";
                    }

                };
            }

        };
        // every store that is given the dialect asks it for its statements
        JdbcSsfOutboxStore outbox = new JdbcSsfOutboxStore(jdbc, dialect, "EASYSSF_", InstantSource.system());
        SsfOutboxEntry queued = outbox.enqueue(SsfOutboxEntry.builder(ALICE, "jti-1", "event", "set").build());
        assertThat(outbox.find(queued.id())).isPresent();
        assertThat(jdbc.statements).anyMatch((sql) -> sql.endsWith("WHERE ID = ? /* dialect */"));
    }

    private static int placeholders(String sql) {
        return (int) sql.chars().filter((character) -> character == '?').count();
    }

}
