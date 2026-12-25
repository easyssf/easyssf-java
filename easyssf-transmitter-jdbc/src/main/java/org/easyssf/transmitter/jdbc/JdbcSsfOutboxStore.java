package org.easyssf.transmitter.jdbc;

import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import org.easyssf.core.jdbc.SsfJdbcDuplicateKeyException;
import org.easyssf.core.jdbc.SsfJdbcException;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.outbox.SsfOutboxClaim;
import org.easyssf.transmitter.outbox.SsfOutboxEntry;
import org.easyssf.transmitter.outbox.SsfOutboxOwner;
import org.easyssf.transmitter.outbox.SsfOutboxStatus;
import org.easyssf.transmitter.outbox.SsfOutboxStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The outbox in a table, {@code EASYSSF_OUTBOX} by default.
 *
 * <p>
 * Every method is a statement, or a few of which each is complete by itself: nothing is
 * locked between two of them, and the store opens no transaction. An entry is claimed and
 * settled by an update that names what the row has to look like, so that of two nodes
 * that try the same only one succeeds. {@link #enqueue(SsfOutboxEntry)} takes part in the
 * transaction of the caller when the {@link SsfJdbcOperations} it is given do: with those
 * of a framework, an event is queued if and only if what caused it was stored.
 *
 * <p>
 * Claiming reads the due entries and takes them one by one. What keeps two drainers from
 * reading at the same instant, and with that an owner with one of them, is the
 * {@link JdbcSsfOutboxLock lock} they share.
 */
public class JdbcSsfOutboxStore implements SsfOutboxStore {

    /** how many characters of an error are kept; the column has room for 2048 bytes */
    private static final int MAX_ERROR_LENGTH = 500;

    private static final List<String> COLUMNS = List.of("ID", "KIND", "ISSUER_KEY", "ISSUER", "OWNER_KEY", "OWNER_NAME",
            "CONTAINER", "DEDUP_KEY", "CORRELATION_ID", "ENTRY_TYPE", "STATUS", "PAYLOAD", "METADATA", "ATTEMPTS",
            "NEXT_ATTEMPT_AT", "LAST_ERROR", "CREATED_AT", "DELIVERED_AT", "CLAIM_TOKEN", "CLAIMED_UNTIL");

    private static final String SELECT = "SELECT ID, KIND, ISSUER, OWNER_NAME, CONTAINER, CORRELATION_ID, ENTRY_TYPE,"
            + " STATUS, PAYLOAD, METADATA, ATTEMPTS, NEXT_ATTEMPT_AT, LAST_ERROR, CREATED_AT, DELIVERED_AT,"
            + " CLAIM_TOKEN, CLAIMED_UNTIL FROM ";

    private static final String QUEUED = "('PENDING', 'HELD')";

    private static final String TERMINAL = "('DELIVERED', 'DEAD_LETTER')";

    private static final String UNCLAIMED = "CLAIM_TOKEN = NULL, CLAIMED_UNTIL = NULL";

    private static final Logger logger = LoggerFactory.getLogger(JdbcSsfOutboxStore.class);

    private static final SecureRandom random = new SecureRandom();

    /** keeps the identifiers of one process in the order they were made */
    private static final AtomicLong sequence = new AtomicLong();

    private final SsfJdbcOperations jdbc;

    private final SsfJdbcDialect dialect;

    private final String table;

    private final InstantSource clock;

    /**
     * On the table with the default name, with the dialect of the database.
     */
    public JdbcSsfOutboxStore(SsfJdbcOperations jdbc) {
        this(jdbc, SsfJdbcDialect.of(jdbc.databaseProductName()), JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX,
                InstantSource.system());
    }

    /**
     * @param jdbc runs the SQL
     * @param dialect the SQL of the database
     * @param tablePrefix the prefix of the table names
     * @param clock tells the time, for a test that lets it pass
     */
    public JdbcSsfOutboxStore(SsfJdbcOperations jdbc, SsfJdbcDialect dialect, String tablePrefix, InstantSource clock) {
        SsfAssert.notNull(jdbc, "jdbc must not be null");
        SsfAssert.notNull(dialect, "dialect must not be null");
        SsfAssert.notNull(clock, "clock must not be null");
        this.jdbc = jdbc;
        this.dialect = dialect;
        this.table = JdbcSsfTransmitterSchema.outboxTable(tablePrefix);
        this.clock = clock;
    }

    private long now() {
        return this.clock.instant().toEpochMilli();
    }

    @Override
    public SsfOutboxEntry enqueue(SsfOutboxEntry entry) {
        SsfAssert.notNull(entry, "entry must not be null");
        SsfAssert.isTrue(entry.status().isQueued(), "an entry is queued as PENDING or HELD");
        String dedupKey = dedupKey(entry.ownedBy(), entry.correlationId());
        Optional<SsfOutboxEntry> existing = findByDedupKey(dedupKey);
        if (existing.isPresent()) {
            return existing.get();
        }
        long now = now();
        String id = newId(now);
        long nextAttemptAt = (entry.nextAttemptAt() != null) ? Math.max(entry.nextAttemptAt().toEpochMilli(), now)
                : now;
        int inserted;
        try {
            inserted = this.jdbc.update(
                    this.dialect.insertIgnoringDuplicates(this.table, COLUMNS, List.of("DEDUP_KEY")), id, entry.kind(),
                    SsfJdbcKeys.of(entry.issuer()), entry.issuer(), ownerKey(entry.ownedBy()), entry.owner(),
                    entry.container(), dedupKey, entry.correlationId(), entry.type(), entry.status().name(),
                    entry.payload(), entry.metadata(), 0, nextAttemptAt, null, now, null, null, null);
        }
        catch (SsfJdbcDuplicateKeyException ex) {
            inserted = 0;
        }
        // another node was faster with the same entry: theirs is the one
        return (inserted == 1) ? find(id).orElseThrow() : findByDedupKey(dedupKey)
            .orElseThrow(() -> new SsfJdbcException("The entry was neither stored nor is it there", null, null));
    }

    @Override
    public Optional<SsfOutboxEntry> find(String id) {
        return first(this.jdbc.query(SELECT + this.table + " WHERE ID = ?", JdbcSsfOutboxStore::entry, id));
    }

    private Optional<SsfOutboxEntry> findByDedupKey(String dedupKey) {
        return first(
                this.jdbc.query(SELECT + this.table + " WHERE DEDUP_KEY = ?", JdbcSsfOutboxStore::entry, dedupKey));
    }

    @Override
    public List<SsfOutboxEntry> claimDue(SsfOutboxClaim claim) {
        SsfAssert.notNull(claim, "claim must not be null");
        if (claim.headsOnly()) {
            return claimHeads(claim);
        }
        long now = now();
        // the owners another tick delivers to right now
        Set<String> busy = new HashSet<>(this.jdbc.query(
                "SELECT DISTINCT OWNER_KEY FROM " + this.table
                        + " WHERE KIND = ? AND CLAIM_TOKEN IS NOT NULL AND CLAIM_TOKEN <> ? AND CLAIMED_UNTIL > ?",
                (row) -> row.getString(1), claim.kind(), claim.token(), now));
        List<Object> args = new ArrayList<>(List.of(claim.kind(), now, now));
        String due = " WHERE KIND = ? AND STATUS = 'PENDING' AND NEXT_ATTEMPT_AT <= ?"
                + " AND (CLAIM_TOKEN IS NULL OR CLAIMED_UNTIL <= ?)";
        if (claim.issuer() != null) {
            due += " AND ISSUER_KEY = ?";
            args.add(SsfJdbcKeys.of(claim.issuer()));
        }
        // more than the batch only where rows are passed over: for owners that are
        // busy, and to give every owner its share
        int rows = (busy.isEmpty() && claim.perOwnerLimit() == 0) ? claim.limit() : Math.max(claim.limit() * 20, 1000);
        Map<String, List<SsfOutboxEntry>> owners = new LinkedHashMap<>();
        for (SsfOutboxEntry entry : this.jdbc.query(SELECT + this.table + due + " ORDER BY CREATED_AT, ID", rows,
                JdbcSsfOutboxStore::entry, args.toArray())) {
            String owner = ownerKey(entry.ownedBy());
            if (!busy.contains(owner)) {
                owners.computeIfAbsent(owner, (key) -> new ArrayList<>()).add(entry);
            }
        }
        long until = now + claim.lease().toMillis();
        List<SsfOutboxEntry> claimed = new ArrayList<>();
        for (SsfOutboxEntry entry : choose(owners, claim.limit(), claim.perOwnerLimit())) {
            // taken only if it still is as it was read: another node may have been faster
            if (this.jdbc.update(
                    "UPDATE " + this.table + " SET CLAIM_TOKEN = ?, CLAIMED_UNTIL = ? WHERE ID = ?"
                            + " AND STATUS = 'PENDING' AND (CLAIM_TOKEN IS NULL OR CLAIMED_UNTIL <= ?)",
                    claim.token(), until, entry.id(), now) == 1) {
                claimed.add(entry.toBuilder().claim(claim.token(), Instant.ofEpochMilli(until)).build());
            }
        }
        return claimed;
    }

    /**
     * Claims the oldest due entry of each owner that has nothing under way. In one
     * statement that passes over rows another claim is taking, where the database can;
     * otherwise by reading the candidates and taking them one by one, of which only one
     * of two claims succeeds for each.
     */
    private List<SsfOutboxEntry> claimHeads(SsfOutboxClaim claim) {
        long now = now();
        long until = now + claim.lease().toMillis();
        List<Object> args = new ArrayList<>(List.of(claim.kind(), now, now));
        StringBuilder candidates = new StringBuilder("SELECT o.ID FROM " + this.table + " o WHERE o.KIND = ?"
                + " AND o.STATUS = 'PENDING' AND o.NEXT_ATTEMPT_AT <= ?"
                + " AND (o.CLAIM_TOKEN IS NULL OR o.CLAIMED_UNTIL <= ?)");
        if (claim.issuer() != null) {
            candidates.append(" AND o.ISSUER_KEY = ?");
            args.add(SsfJdbcKeys.of(claim.issuer()));
        }
        if (!claim.excludedOwners().isEmpty()) {
            candidates.append(" AND o.OWNER_KEY NOT IN (")
                .append(String.join(", ", claim.excludedOwners().stream().map((owner) -> "?").toList()))
                .append(")");
            claim.excludedOwners().forEach((owner) -> args.add(ownerKey(owner)));
        }
        // nothing of an owner that has an entry under way, and of the others the oldest
        // due entry only: no older one that is due as well
        candidates.append(" AND NOT EXISTS (SELECT 1 FROM " + this.table + " b WHERE b.KIND = o.KIND"
                + " AND b.OWNER_KEY = o.OWNER_KEY AND b.STATUS = 'PENDING' AND ((b.CLAIM_TOKEN IS NOT NULL"
                + " AND b.CLAIMED_UNTIL > ?) OR (b.NEXT_ATTEMPT_AT <= ? AND (b.CREATED_AT < o.CREATED_AT"
                + " OR (b.CREATED_AT = o.CREATED_AT AND b.ID < o.ID))))) ORDER BY o.CREATED_AT, o.ID");
        args.add(now);
        args.add(now);

        String statement = this.dialect.claimSkippingLocked(this.table, candidates.toString(), claim.limit());
        if (statement != null) {
            List<Object> all = new ArrayList<>(List.of(claim.token(), until));
            all.addAll(args);
            int taken;
            try {
                taken = this.jdbc.update(statement, all.toArray());
            }
            catch (SsfJdbcException ex) {
                // two claims that wait for each other: the database ends one of them,
                // which claims with its next round. Said aloud, as a statement the
                // database does not understand ends here as well
                logger.warn(
                        "Could not claim entries of the outbox, trying again with the next round: " + ex.getMessage());
                return List.of();
            }
            if (taken == 0) {
                return List.of();
            }
            // the entries of this claim, not what the tick may still hold of an earlier
            // one: those have another end of their lease, or are settled by now
            return this.jdbc.query(
                    SELECT + this.table + " WHERE KIND = ? AND CLAIM_TOKEN = ? AND CLAIMED_UNTIL = ?"
                            + " AND STATUS = 'PENDING' ORDER BY CREATED_AT, ID",
                    JdbcSsfOutboxStore::entry, claim.kind(), claim.token(), until);
        }
        List<SsfOutboxEntry> claimed = new ArrayList<>();
        for (String id : this.jdbc.query(candidates.toString(), claim.limit(), (row) -> row.getString(1),
                args.toArray())) {
            if (this.jdbc.update(
                    "UPDATE " + this.table + " SET CLAIM_TOKEN = ?, CLAIMED_UNTIL = ? WHERE ID = ?"
                            + " AND STATUS = 'PENDING' AND (CLAIM_TOKEN IS NULL OR CLAIMED_UNTIL <= ?)",
                    claim.token(), until, id, now) == 1) {
                find(id).ifPresent(claimed::add);
            }
        }
        return claimed;
    }

    private static List<SsfOutboxEntry> choose(Map<String, List<SsfOutboxEntry>> owners, int limit, int perOwnerLimit) {
        List<SsfOutboxEntry> chosen = new ArrayList<>();
        if (perOwnerLimit == 0) {
            owners.values().forEach(chosen::addAll);
            chosen.sort((one, other) -> {
                int byTime = one.createdAt().compareTo(other.createdAt());
                return (byTime != 0) ? byTime : one.id().compareTo(other.id());
            });
            return (chosen.size() > limit) ? chosen.subList(0, limit) : chosen;
        }
        // the owners are in the order of their oldest entry; go round until the batch is
        // full or nothing is left
        List<Iterator<SsfOutboxEntry>> rounds = owners.values().stream().map(List::iterator).toList();
        boolean took = true;
        while (took && chosen.size() < limit) {
            took = false;
            for (Iterator<SsfOutboxEntry> owner : rounds) {
                for (int taken = 0; taken < perOwnerLimit && owner.hasNext() && chosen.size() < limit; taken++) {
                    chosen.add(owner.next());
                    took = true;
                }
            }
        }
        return chosen;
    }

    @Override
    public Optional<SsfOutboxEntry> findClaimed(String id, String token) {
        return first(this.jdbc.query(SELECT + this.table + " WHERE ID = ? AND CLAIM_TOKEN = ? AND STATUS = 'PENDING'",
                JdbcSsfOutboxStore::entry, id, token));
    }

    @Override
    public Optional<SsfOutboxEntry> markDelivered(String id, String token) {
        return settle(id, token, "STATUS = 'DELIVERED', ATTEMPTS = ATTEMPTS + 1, DELIVERED_AT = ?, LAST_ERROR = NULL",
                now());
    }

    @Override
    public Optional<SsfOutboxEntry> recordFailure(String id, String token, Instant nextAttemptAt, String error) {
        SsfAssert.notNull(nextAttemptAt, "nextAttemptAt must not be null");
        return settle(id, token, "ATTEMPTS = ATTEMPTS + 1, NEXT_ATTEMPT_AT = ?, LAST_ERROR = ?",
                nextAttemptAt.toEpochMilli(), truncate(error));
    }

    @Override
    public Optional<SsfOutboxEntry> defer(String id, String token, Instant notBefore, String reason) {
        SsfAssert.notNull(notBefore, "notBefore must not be null");
        return settle(id, token, "NEXT_ATTEMPT_AT = ?, LAST_ERROR = ?", notBefore.toEpochMilli(), truncate(reason));
    }

    @Override
    public Optional<SsfOutboxEntry> markDeadLetter(String id, String token, String error, boolean attempted) {
        return settle(id, token, "STATUS = 'DEAD_LETTER', ATTEMPTS = ATTEMPTS + ?, LAST_ERROR = ?", attempted ? 1 : 0,
                truncate(error));
    }

    /**
     * Settles an entry if it is still pending and held by the tick: a lease that ran out
     * does not matter as long as nobody else took the entry.
     */
    private Optional<SsfOutboxEntry> settle(String id, String token, String changes, Object... values) {
        List<Object> args = new ArrayList<>(List.of(values));
        args.add(id);
        args.add(token);
        int settled = this.jdbc.update("UPDATE " + this.table + " SET " + changes + ", " + UNCLAIMED
                + " WHERE ID = ? AND CLAIM_TOKEN = ? AND STATUS = 'PENDING'", args.toArray());
        return (settled == 1) ? find(id) : Optional.empty();
    }

    @Override
    public int releaseClaims(Collection<String> ids, String token) {
        SsfAssert.notNull(ids, "ids must not be null");
        int released = 0;
        for (String id : ids) {
            released += this.jdbc
                .update("UPDATE " + this.table + " SET " + UNCLAIMED + " WHERE ID = ? AND CLAIM_TOKEN = ?", id, token);
        }
        return released;
    }

    @Override
    public int hold(SsfOutboxOwner owner) {
        return this.jdbc.update("UPDATE " + this.table + " SET STATUS = 'HELD', " + UNCLAIMED
                + " WHERE KIND = ? AND OWNER_KEY = ? AND STATUS = 'PENDING'", owner.kind(), ownerKey(owner));
    }

    @Override
    public int release(SsfOutboxOwner owner) {
        return this.jdbc.update(
                "UPDATE " + this.table + " SET STATUS = 'PENDING', NEXT_ATTEMPT_AT = ?"
                        + " WHERE KIND = ? AND OWNER_KEY = ? AND STATUS = 'HELD'",
                now(), owner.kind(), ownerKey(owner));
    }

    @Override
    public int discardQueued(SsfOutboxOwner owner) {
        return this.jdbc.update(
                "DELETE FROM " + this.table + " WHERE KIND = ? AND OWNER_KEY = ? AND STATUS IN " + QUEUED, owner.kind(),
                ownerKey(owner));
    }

    @Override
    public int changeKind(SsfOutboxOwner owner, String kind) {
        SsfAssert.notNull(owner, "owner must not be null");
        SsfAssert.hasText(kind, "kind must not be empty");
        if (owner.kind().equals(kind)) {
            return 0;
        }
        return this.jdbc.update(
                "UPDATE " + this.table + " SET KIND = ?, " + UNCLAIMED
                        + " WHERE KIND = ? AND OWNER_KEY = ? AND STATUS IN " + QUEUED,
                kind, owner.kind(), ownerKey(owner));
    }

    @Override
    public List<SsfOutboxEntry> findPending(SsfOutboxOwner owner, int limit) {
        SsfAssert.notNull(owner, "owner must not be null");
        if (limit <= 0) {
            return List.of();
        }
        return this.jdbc.query(
                SELECT + this.table
                        + " WHERE KIND = ? AND OWNER_KEY = ? AND STATUS = 'PENDING' ORDER BY CREATED_AT, ID",
                limit, JdbcSsfOutboxStore::entry, owner.kind(), ownerKey(owner));
    }

    @Override
    public long count(SsfOutboxOwner owner, SsfOutboxStatus status) {
        SsfAssert.notNull(owner, "owner must not be null");
        SsfAssert.notNull(status, "status must not be null");
        return this.jdbc
            .query("SELECT COUNT(*) FROM " + this.table + " WHERE KIND = ? AND OWNER_KEY = ? AND STATUS = ?",
                    (row) -> row.getLong(1), owner.kind(), ownerKey(owner), status.name())
            .get(0);
    }

    @Override
    public Set<String> acknowledge(SsfOutboxOwner owner, Collection<String> correlationIds) {
        SsfAssert.notNull(owner, "owner must not be null");
        Set<String> acknowledged = new LinkedHashSet<>();
        if (correlationIds == null) {
            return acknowledged;
        }
        long now = now();
        for (String correlationId : correlationIds) {
            // by the key of this owner: an identifier of another owner's entry finds
            // nothing
            if (this.jdbc.update(
                    "UPDATE " + this.table + " SET STATUS = 'DELIVERED', DELIVERED_AT = ?, LAST_ERROR = NULL, "
                            + UNCLAIMED + " WHERE DEDUP_KEY = ? AND KIND = ? AND STATUS = 'PENDING'",
                    now, dedupKey(owner, correlationId), owner.kind()) == 1) {
                acknowledged.add(correlationId);
            }
        }
        return acknowledged;
    }

    @Override
    public Set<String> reject(SsfOutboxOwner owner, Map<String, String> reasons) {
        SsfAssert.notNull(owner, "owner must not be null");
        Set<String> rejected = new LinkedHashSet<>();
        if (reasons == null) {
            return rejected;
        }
        reasons.forEach((correlationId, reason) -> {
            if (this.jdbc.update(
                    "UPDATE " + this.table + " SET STATUS = 'DEAD_LETTER', LAST_ERROR = ?, " + UNCLAIMED
                            + " WHERE DEDUP_KEY = ? AND KIND = ? AND STATUS = 'PENDING'",
                    truncate(reason), dedupKey(owner, correlationId), owner.kind()) == 1) {
                rejected.add(correlationId);
            }
        });
        return rejected;
    }

    @Override
    public List<SsfOutboxEntry> expireQueued(String kind, String issuer, Instant createdBefore, int limit,
            String reason) {
        SsfAssert.hasText(kind, "kind must not be empty");
        SsfAssert.notNull(createdBefore, "createdBefore must not be null");
        if (limit <= 0) {
            return List.of();
        }
        long now = now();
        String old = " AND STATUS IN " + QUEUED + " AND CREATED_AT < ? AND (CLAIM_TOKEN IS NULL OR CLAIMED_UNTIL <= ?)";
        List<Object> args = new ArrayList<>(List.of(kind, createdBefore.toEpochMilli(), now));
        String issuerIs = "";
        if (issuer != null) {
            issuerIs = " AND ISSUER_KEY = ?";
            args.add(SsfJdbcKeys.of(issuer));
        }
        List<SsfOutboxEntry> expired = new ArrayList<>();
        for (String id : this.jdbc.query(
                "SELECT ID FROM " + this.table + " WHERE KIND = ?" + old + issuerIs + " ORDER BY CREATED_AT, ID", limit,
                (row) -> row.getString(1), args.toArray())) {
            if (this.jdbc.update("UPDATE " + this.table + " SET STATUS = 'DEAD_LETTER', LAST_ERROR = ?, " + UNCLAIMED
                    + " WHERE ID = ?" + old, truncate(reason), id, createdBefore.toEpochMilli(), now) == 1) {
                find(id).ifPresent(expired::add);
            }
        }
        return expired;
    }

    @Override
    public int purge(String kind, String issuer, SsfOutboxStatus status, Instant before) {
        SsfAssert.hasText(kind, "kind must not be empty");
        SsfAssert.isTrue(status != null && SsfOutboxStatus.TERMINAL.contains(status),
                "only DELIVERED and DEAD_LETTER entries are purged");
        SsfAssert.notNull(before, "before must not be null");
        String since = (status == SsfOutboxStatus.DELIVERED) ? "DELIVERED_AT" : "CREATED_AT";
        List<Object> args = new ArrayList<>(List.of(kind, status.name(), before.toEpochMilli()));
        String issuerIs = "";
        if (issuer != null) {
            issuerIs = " AND ISSUER_KEY = ?";
            args.add(SsfJdbcKeys.of(issuer));
        }
        return this.jdbc.update(
                "DELETE FROM " + this.table + " WHERE KIND = ? AND STATUS = ? AND " + since + " < ?" + issuerIs,
                args.toArray());
    }

    @Override
    public int requeue(String kind, Collection<String> ids) {
        SsfAssert.hasText(kind, "kind must not be empty");
        SsfAssert.notNull(ids, "ids must not be null");
        long now = now();
        int requeued = 0;
        for (String id : ids) {
            requeued += this.jdbc.update("UPDATE " + this.table
                    + " SET STATUS = 'PENDING', ATTEMPTS = 0, CREATED_AT = ?, NEXT_ATTEMPT_AT = ?,"
                    + " DELIVERED_AT = NULL, LAST_ERROR = NULL, " + UNCLAIMED + " WHERE ID = ? AND KIND = ?"
                    + " AND STATUS IN " + TERMINAL, now, now, id, kind);
        }
        return requeued;
    }

    @Override
    public List<SsfOutboxEntry> findByStatus(String kind, String issuer, SsfOutboxStatus status, int limit) {
        SsfAssert.hasText(kind, "kind must not be empty");
        SsfAssert.notNull(status, "status must not be null");
        if (limit <= 0) {
            return List.of();
        }
        List<Object> args = new ArrayList<>(List.of(kind, status.name()));
        String issuerIs = "";
        if (issuer != null) {
            issuerIs = " AND ISSUER_KEY = ?";
            args.add(SsfJdbcKeys.of(issuer));
        }
        return this.jdbc.query(
                SELECT + this.table + " WHERE KIND = ? AND STATUS = ?" + issuerIs + " ORDER BY CREATED_AT, ID", limit,
                JdbcSsfOutboxStore::entry, args.toArray());
    }

    @Override
    public int delete(String kind, Collection<String> ids) {
        SsfAssert.hasText(kind, "kind must not be empty");
        SsfAssert.notNull(ids, "ids must not be null");
        int deleted = 0;
        for (String id : ids) {
            deleted += this.jdbc.update("DELETE FROM " + this.table + " WHERE ID = ? AND KIND = ?", id, kind);
        }
        return deleted;
    }

    @Override
    public Map<SsfOutboxStatus, Long> countByStatus(String kind, String issuer) {
        SsfAssert.hasText(kind, "kind must not be empty");
        List<Object> args = new ArrayList<>(List.of(kind));
        String issuerIs = "";
        if (issuer != null) {
            issuerIs = " AND ISSUER_KEY = ?";
            args.add(SsfJdbcKeys.of(issuer));
        }
        Map<SsfOutboxStatus, Long> counts = new EnumMap<>(SsfOutboxStatus.class);
        this.jdbc
            .query("SELECT STATUS, COUNT(*) FROM " + this.table + " WHERE KIND = ?" + issuerIs + " GROUP BY STATUS",
                    (row) -> Map.entry(SsfOutboxStatus.valueOf(row.getString(1)), row.getLong(2)), args.toArray())
            .forEach((count) -> counts.put(count.getKey(), count.getValue()));
        return counts;
    }

    private static String ownerKey(SsfOutboxOwner owner) {
        return SsfJdbcKeys.of(owner.issuer(), owner.name());
    }

    /**
     * An owner has one entry for a correlation identifier, whatever its kind: a SET is
     * queued once for a stream, pushed or polled.
     */
    private static String dedupKey(SsfOutboxOwner owner, String correlationId) {
        return SsfJdbcKeys.of(owner.issuer(), owner.name(), correlationId);
    }

    /**
     * An identifier that starts with the time, so that entries queued in the same
     * millisecond by one process keep their order: 36 characters, as a UUID has.
     */
    private static String newId(long now) {
        return String.format("%012x-%08x-%014x", now, sequence.incrementAndGet() & 0xffffffffL,
                random.nextLong() & 0xffffffffffffffL);
    }

    private static String truncate(String error) {
        if (error == null || error.length() <= MAX_ERROR_LENGTH) {
            return error;
        }
        int end = MAX_ERROR_LENGTH;
        // do not split a surrogate pair
        if (Character.isHighSurrogate(error.charAt(end - 1))) {
            end--;
        }
        return error.substring(0, end) + "...";
    }

    private static <T> Optional<T> first(List<T> rows) {
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    private static SsfOutboxEntry entry(ResultSet row) throws SQLException {
        String claimToken = row.getString("CLAIM_TOKEN");
        return SsfOutboxEntry
            .builder(new SsfOutboxOwner(row.getString("KIND"), row.getString("ISSUER"), row.getString("OWNER_NAME")),
                    row.getString("CORRELATION_ID"), row.getString("ENTRY_TYPE"), row.getString("PAYLOAD"))
            .id(row.getString("ID"))
            .container(row.getString("CONTAINER"))
            .status(SsfOutboxStatus.valueOf(row.getString("STATUS")))
            .metadata(row.getString("METADATA"))
            .attempts(row.getInt("ATTEMPTS"))
            .nextAttemptAt(instant(row, "NEXT_ATTEMPT_AT"))
            .lastError(row.getString("LAST_ERROR"))
            .createdAt(instant(row, "CREATED_AT"))
            .deliveredAt(instant(row, "DELIVERED_AT"))
            .claim(claimToken, instant(row, "CLAIMED_UNTIL"))
            .build();
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        long millis = row.getLong(column);
        return row.wasNull() ? null : Instant.ofEpochMilli(millis);
    }

}
