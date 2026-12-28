package org.easyssf.core.jdbc;

import java.time.Duration;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;
import java.util.TreeMap;

import org.easyssf.core.support.SsfAssert;

/**
 * Brings the tables of a set of stores to the schema their release needs, one numbered
 * migration after the other, and remembers in a version table which ones ran. The table
 * is shared: each row names the component its migration belongs to, and a migrator is one
 * component's. A slim stand-in for a migration tool, for an application that has none:
 * one that has runs the same scripts with its tool and leaves this aside.
 *
 * <p>
 * A migration is a number, a few words and its statements: a new table or column, another
 * type for a column, an index. Migrations are applied in the order of their numbers, each
 * once. Of several nodes that start at the same time one applies a migration and the
 * others wait for it: the node that writes the row of a version first is the one. A node
 * therefore decides nothing by the tables it finds before it has that row, see
 * {@link Applier}.
 *
 * <p>
 * Most databases do not undo the statements of a schema change when a later one fails. So
 * a migration that fails stays noted as started and not finished, and every later start
 * refuses with its number, until somebody has looked at the tables, finished or undone
 * what it did, and removed its row from the version table.
 */
public final class SsfJdbcMigrator {

    /**
     * A step from one version of a schema to the next.
     *
     * @param version its number, 1 for the first; a schema is at the version of the
     * highest migration that finished
     * @param description a few words on what it does, kept in the version table
     * @param statements what it runs, in this order
     * @param patience how long a node waits for another one that applies this migration,
     * for one that takes long: an index on a large table, a table that is rebuilt.
     * {@code null} for the patience of the migrator, {@link SsfJdbcMigrator#setPatience}.
     * The node that applies the migration is not held to it; its statements take as long
     * as the database lets them
     */
    public record Migration(
            int version,
            String description,
            List<String> statements,
            Duration patience
    ) {

        public Migration {
            SsfAssert.isTrue(version > 0, "version must be positive");
            SsfAssert.hasText(description, "description must not be empty");
            SsfAssert.isTrue(patience == null || !patience.isNegative(), "patience must not be negative");
            statements = (statements != null) ? List.copyOf(statements) : List.of();
        }

        public Migration(int version, String description, List<String> statements) {
            this(version, description, statements, null);
        }

    }

    /**
     * Brings a schema to a migration in another way than by its statements, where the
     * state of the database asks for it: tables that are there from a release before the
     * schema had versions, for example.
     */
    @FunctionalInterface
    public interface Applier {

        /**
         * Called by the node that applies the migration and by no other, after it noted
         * the migration as started: what it finds in the database is not changed by
         * another node meanwhile.
         * @return whether the schema is where the migration leaves it now; {@code false}
         * to have the statements of the migration run
         */
        boolean apply(Migration migration);

    }

    /**
     * The component of what a receiver and a transmitter share.
     */
    public static final String COMMON = "common";

    /**
     * The component of the stores of a receiver.
     */
    public static final String RECEIVER = "receiver";

    /**
     * The component of the stores of a transmitter.
     */
    public static final String TRANSMITTER = "transmitter";

    private final SsfJdbcOperations jdbc;

    private final String versionTable;

    private final String component;

    private InstantSource clock = InstantSource.system();

    private Duration patience = Duration.ofMinutes(2);

    /**
     * @param jdbc runs the statements
     * @param versionTable the name of the table that says which migrations ran; created
     * when it is missing. Several sets of stores in one database share it
     * @param component whose migrations these are, in lower case: {@value #RECEIVER},
     * {@value #TRANSMITTER} or {@value #COMMON}. Each has version numbers of its own, and
     * a migrator sees and writes the rows of its component only, so that a receiver and a
     * transmitter in one database do not take the migrations of the other for theirs
     */
    public SsfJdbcMigrator(SsfJdbcOperations jdbc, String versionTable, String component) {
        SsfAssert.notNull(jdbc, "jdbc must not be null");
        SsfAssert.isTrue(versionTable != null && versionTable.matches("[A-Za-z0-9_.]+"),
                "versionTable may only consist of letters, digits, '_' and '.'");
        SsfAssert.isTrue(component != null && component.matches("[a-z][a-z0-9_]{0,31}"),
                "component has to be up to 32 lower-case letters, digits and underscores, starting with a letter");
        this.jdbc = jdbc;
        this.versionTable = versionTable;
        this.component = component;
    }

    public void setClock(InstantSource clock) {
        SsfAssert.notNull(clock, "clock must not be null");
        this.clock = clock;
    }

    /**
     * Sets how long to wait for a migration another node has started, 2 minutes by
     * default. After that the migration counts as failed. A migration that is known to
     * take longer says so itself, see {@link Migration#patience()}.
     */
    public void setPatience(Duration patience) {
        SsfAssert.isTrue(patience != null && !patience.isNegative(), "patience must not be negative");
        this.patience = patience;
    }

    /**
     * @return the version the schema is at: the highest migration that finished. Empty if
     * none did, or if there is no version table
     */
    public OptionalInt version() {
        if (!this.jdbc.tableExists(this.versionTable)) {
            return OptionalInt.empty();
        }
        return rows().entrySet().stream().filter((row) -> row.getValue() != null).mapToInt(Map.Entry::getKey).max();
    }

    /**
     * @return whether the version table has a row of this component, finished or not.
     * Without one the tables of the component are new, or older than their versions, or
     * kept by other means
     */
    public boolean started() {
        return this.jdbc.tableExists(this.versionTable) && !rows().isEmpty();
    }

    /**
     * Says whether the schema is where the given migrations bring it, without changing
     * anything: for an application that changes its schema by other means and wants to
     * know at startup that it did.
     * @param migrations the migrations of the release
     * @return what is wrong, in a sentence; {@code null} if nothing is
     */
    public String mismatch(List<Migration> migrations) {
        if (!this.jdbc.tableExists(this.versionTable)) {
            return "there is no table " + this.versionTable;
        }
        Map<Integer, Long> rows = rows();
        for (Migration migration : ordered(migrations)) {
            if (!rows.containsKey(migration.version())) {
                return "migration " + name(migration) + " was not applied";
            }
            if (rows.get(migration.version()) == null) {
                return "migration " + name(migration) + " was started and did not finish";
            }
        }
        return null;
    }

    /**
     * Notes migrations as applied without running them: for tables that were created
     * before there was a version table, or by a script that brings a schema to that
     * version at once. A version that is noted already is left as it is.
     * @param migrations the migrations the tables are at
     */
    public void baseline(List<Migration> migrations) {
        createVersionTable();
        Map<Integer, Long> rows = rows();
        for (Migration migration : ordered(migrations)) {
            if (!rows.containsKey(migration.version())) {
                long now = this.clock.millis();
                try {
                    this.jdbc.update("INSERT INTO " + this.versionTable
                            + " (COMPONENT, VERSION, DESCRIPTION, STARTED_AT, FINISHED_AT) VALUES (?, ?, ?, ?, ?)",
                            this.component, migration.version(), description(migration), now, now);
                }
                catch (SsfJdbcDuplicateKeyException ex) {
                    // another node noted it
                }
            }
        }
    }

    /**
     * Applies the migrations that have not run yet, in the order of their versions.
     * @param migrations all migrations of the release; the ones that ran are passed over
     * @return the migrations this call applied
     * @throws SsfJdbcException if a migration fails, or one that was started earlier or
     * elsewhere has not finished: nothing after it is applied
     */
    public List<Migration> migrate(List<Migration> migrations) {
        return migrate(migrations, (migration) -> false);
    }

    /**
     * Applies the migrations that have not run yet, in the order of their versions, each
     * by the given applier or, where that declines, by its statements.
     *
     * <p>
     * What depends on the state of the database belongs into the applier and not before
     * this call: several nodes that look at a database at the same time see the tables
     * one of them is just creating.
     * @param migrations all migrations of the release; the ones that ran are passed over
     * @param applier asked for every migration this node applies
     * @return the migrations whose statements this call ran; not the ones the applier
     * found the schema at
     * @throws SsfJdbcException if a migration fails, or one that was started earlier or
     * elsewhere has not finished: nothing after it is applied
     */
    public List<Migration> migrate(List<Migration> migrations, Applier applier) {
        SsfAssert.notNull(applier, "applier must not be null");
        List<Migration> ordered = ordered(migrations);
        createVersionTable();
        List<Migration> applied = new ArrayList<>();
        for (Migration migration : ordered) {
            Map<Integer, Long> rows = rows();
            if (rows.containsKey(migration.version())) {
                if (rows.get(migration.version()) == null) {
                    awaitFinished(migration);
                }
                continue;
            }
            if (!claim(migration)) {
                // another node was faster
                awaitFinished(migration);
                continue;
            }
            boolean there;
            try {
                there = applier.apply(migration);
            }
            catch (RuntimeException ex) {
                throw new SsfJdbcException(
                        "Migration " + name(migration) + " failed: " + ex.getMessage() + ". " + repair(migration),
                        (ex instanceof SsfJdbcException jdbc) ? jdbc.getSqlState() : null, ex);
            }
            for (String statement : there ? List.<String>of() : migration.statements()) {
                try {
                    this.jdbc.execute(statement);
                }
                catch (RuntimeException ex) {
                    throw new SsfJdbcException(
                            "Migration " + name(migration) + " failed at: " + firstLine(statement) + ". "
                                    + repair(migration),
                            (ex instanceof SsfJdbcException jdbc) ? jdbc.getSqlState() : null, ex);
                }
            }
            this.jdbc.update("UPDATE " + this.versionTable + " SET FINISHED_AT = ? WHERE COMPONENT = ? AND VERSION = ?",
                    this.clock.millis(), this.component, migration.version());
            if (!there) {
                applied.add(migration);
            }
        }
        return applied;
    }

    private boolean claim(Migration migration) {
        try {
            return this.jdbc.update(
                    "INSERT INTO " + this.versionTable
                            + " (COMPONENT, VERSION, DESCRIPTION, STARTED_AT) VALUES (?, ?, ?, ?)",
                    this.component, migration.version(), description(migration), this.clock.millis()) == 1;
        }
        catch (SsfJdbcDuplicateKeyException ex) {
            return false;
        }
    }

    private void awaitFinished(Migration migration) {
        Duration patience = (migration.patience() != null) ? migration.patience() : this.patience;
        long deadline = System.nanoTime() + patience.toNanos();
        while (true) {
            Map<Integer, Long> rows = rows();
            if (rows.containsKey(migration.version()) && rows.get(migration.version()) != null) {
                return;
            }
            if (System.nanoTime() >= deadline) {
                throw new SsfJdbcException(
                        "Migration " + name(migration) + " was started and did not finish. " + repair(migration), null,
                        null);
            }
            try {
                Thread.sleep(200);
            }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new SsfJdbcException("Interrupted while waiting for migration " + name(migration), null, ex);
            }
        }
    }

    private String repair(Migration migration) {
        return "Look at what it left behind, finish or undo it, and remove the row of version " + migration.version()
                + " of the component '" + this.component + "' from " + this.versionTable
                + " to have it applied again, or set its FINISHED_AT if the schema " + "is as the migration leaves it";
    }

    /**
     * The versions that were started, each with when it finished or {@code null}.
     */
    private Map<Integer, Long> rows() {
        Map<Integer, Long> rows = new TreeMap<>();
        this.jdbc.query("SELECT VERSION, FINISHED_AT FROM " + this.versionTable + " WHERE COMPONENT = ?", (row) -> {
            int version = row.getInt(1);
            long finishedAt = row.getLong(2);
            // of the column that was read last
            rows.put(version, row.wasNull() ? null : finishedAt);
            return null;
        }, this.component);
        return rows;
    }

    private void createVersionTable() {
        if (this.jdbc.tableExists(this.versionTable)) {
            return;
        }
        String name = (this.jdbc.databaseProductName() != null)
                ? this.jdbc.databaseProductName().toLowerCase(Locale.ROOT) : "";
        // the two types the databases do not share a name for
        String time = name.contains("oracle") ? "NUMBER(19)" : "BIGINT";
        String text = name.contains("oracle") ? "VARCHAR2(255 CHAR)"
                : name.contains("sql server") ? "NVARCHAR(255)" : "VARCHAR(255)";
        try {
            this.jdbc.execute("CREATE TABLE " + this.versionTable + " (COMPONENT VARCHAR(32) NOT NULL, "
                    + "VERSION INTEGER NOT NULL, DESCRIPTION " + text + " NOT NULL, STARTED_AT " + time
                    + " NOT NULL, FINISHED_AT " + time + ", CONSTRAINT " + this.versionTable.replace('.', '_')
                    + "_PK PRIMARY KEY (COMPONENT, VERSION))");
        }
        catch (SsfJdbcException ex) {
            // another node created it at the same moment
            if (!this.jdbc.tableExists(this.versionTable)) {
                throw ex;
            }
        }
    }

    private static List<Migration> ordered(List<Migration> migrations) {
        SsfAssert.notNull(migrations, "migrations must not be null");
        List<Migration> ordered = new ArrayList<>(migrations);
        ordered.sort(Comparator.comparingInt(Migration::version));
        for (int index = 1; index < ordered.size(); index++) {
            SsfAssert.isTrue(ordered.get(index).version() != ordered.get(index - 1).version(),
                    "two migrations have the version " + ordered.get(index).version());
        }
        return ordered;
    }

    private String name(Migration migration) {
        return migration.version() + " of '" + this.component + "' (" + migration.description() + ")";
    }

    private static String description(Migration migration) {
        String description = migration.description();
        return (description.length() > 255) ? description.substring(0, 255) : description;
    }

    private static String firstLine(String statement) {
        String line = statement.strip().lines().findFirst().orElse("");
        return (line.length() > 120) ? line.substring(0, 120) + "..." : line;
    }

}
