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
import java.util.function.Supplier;

import org.easyssf.core.jdbc.SsfJdbcDuplicateKeyException;
import org.easyssf.core.jdbc.SsfJdbcException;
import org.easyssf.core.jdbc.SsfJdbcKeys;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.outbox.SsfOutboxClaim;
import org.easyssf.transmitter.outbox.SsfOutboxEntry;
import org.easyssf.transmitter.outbox.SsfOutboxListener.DeadLetterCause;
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
 * {@link JdbcSsfTransmitterLock lock} they share.
 */
public class JdbcSsfOutboxStore implements SsfOutboxStore {

    /** how many characters of an error are kept; the column has room for 2048 bytes */
    private static final int MAX_ERROR_LENGTH = 500;

    private static final Logger logger = LoggerFactory.getLogger(JdbcSsfOutboxStore.class);

    /** how often a statement is run that the database ended to break a deadlock */
    private static final int DEADLOCK_ATTEMPTS = 5;

    private static final SecureRandom random = new SecureRandom();

    /** keeps the identifiers of one process in the order they were made */
    private static final AtomicLong sequence = new AtomicLong();

    private final SsfJdbcOperations jdbc;

    private final SsfTransmitterJdbcStatements sql;

    private final InstantSource clock;

    /**
     * On the table with the default name, with the dialect of the database.
     */
    public JdbcSsfOutboxStore(SsfJdbcOperations jdbc) {
        this(jdbc, SsfTransmitterJdbcStatements.of(jdbc), InstantSource.system());
    }

    /**
     * @param jdbc runs the SQL
     * @param dialect the SQL of the database
     * @param tablePrefix the prefix of the table names
     * @param clock tells the time, for a test that lets it pass
     */
    public JdbcSsfOutboxStore(SsfJdbcOperations jdbc, SsfJdbcDialect dialect, String tablePrefix, InstantSource clock) {
        this(jdbc, statements(dialect, tablePrefix), clock);
    }

    /**
     * @param jdbc runs the SQL
     * @param statements the SQL, for an installation with statements of its own
     * @param clock tells the time, for a test that lets it pass
     */
    public JdbcSsfOutboxStore(SsfJdbcOperations jdbc, SsfTransmitterJdbcStatements statements, InstantSource clock) {
        SsfAssert.notNull(jdbc, "jdbc must not be null");
        SsfAssert.notNull(statements, "statements must not be null");
        SsfAssert.notNull(clock, "clock must not be null");
        this.jdbc = jdbc;
        this.sql = statements;
        this.clock = clock;
    }

    private long now() {
        return this.clock.instant().toEpochMilli();
    }

    @Override
    public Optional<SsfOutboxEntry> enqueueIfAbsent(SsfOutboxEntry entry) {
        SsfAssert.notNull(entry, "entry must not be null");
        SsfAssert.isTrue(entry.status().isQueued(), "an entry is queued as PENDING or HELD");
        String dedupKey = dedupKey(entry.ownedBy(), entry.correlationId());
        if (findByDedupKey(dedupKey).isPresent()) {
            return Optional.empty();
        }
        long now = now();
        String id = newId(now);
        long nextAttemptAt = (entry.nextAttemptAt() != null) ? Math.max(entry.nextAttemptAt().toEpochMilli(), now)
                : now;
        int inserted;
        try {
            // not retried: in a transaction of the caller a deadlock ends the transaction
            inserted = this.jdbc.update(this.sql.outboxInsert(), id, entry.kind(), SsfJdbcKeys.of(entry.issuer()),
                    entry.issuer(), ownerKey(entry.ownedBy()), entry.owner(), entry.container(), dedupKey,
                    entry.correlationId(), entry.type(), entry.status().name(), entry.payload(), entry.metadata(), 0,
                    nextAttemptAt, null, null, now, null, null, null);
        }
        catch (SsfJdbcDuplicateKeyException ex) {
            inserted = 0;
        }
        // another node was faster with the same entry: theirs is the one
        return (inserted == 1) ? Optional.of(find(id).orElseThrow()) : Optional.empty();
    }

    @Override
    public Optional<SsfOutboxEntry> find(String id) {
        return first(this.jdbc.query(this.sql.outboxSelectById(), JdbcSsfOutboxStore::entry, id));
    }

    @Override
    public Optional<SsfOutboxEntry> find(SsfOutboxOwner owner, String correlationId) {
        SsfAssert.notNull(owner, "owner must not be null");
        return findByDedupKey(dedupKey(owner, correlationId));
    }

    private Optional<SsfOutboxEntry> findByDedupKey(String dedupKey) {
        return first(this.jdbc.query(this.sql.outboxSelectByDedupKey(), JdbcSsfOutboxStore::entry, dedupKey));
    }

    @Override
    public List<SsfOutboxEntry> claimDue(SsfOutboxClaim claim) {
        SsfAssert.notNull(claim, "claim must not be null");
        if (claim.headsOnly()) {
            return claimHeads(claim);
        }
        long now = now();
        // the owners another tick delivers to right now
        Set<String> busy = new HashSet<>(this.jdbc.query(this.sql.outboxSelectBusyOwners(), (row) -> row.getString(1),
                claim.kind(), claim.token(), now));
        List<Object> args = new ArrayList<>(List.of(claim.kind(), now, now));
        if (claim.issuer() != null) {
            args.add(SsfJdbcKeys.of(claim.issuer()));
        }
        // more than the batch only where rows are passed over: for owners that are
        // busy, and to give every owner its share
        int rows = (busy.isEmpty() && claim.perOwnerLimit() == 0) ? claim.limit() : Math.max(claim.limit() * 20, 1000);
        Map<String, List<SsfOutboxEntry>> owners = new LinkedHashMap<>();
        for (SsfOutboxEntry entry : this.jdbc.query(this.sql.outboxSelectDue(claim.issuer() != null), rows,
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
            if (update(this.sql.outboxClaim(), claim.token(), until, entry.id(), claim.kind(), now, now) == 1) {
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
        boolean forIssuer = claim.issuer() != null;
        if (forIssuer) {
            args.add(SsfJdbcKeys.of(claim.issuer()));
        }
        claim.excludedOwners().forEach((owner) -> args.add(ownerKey(owner)));
        args.add(now);
        args.add(now);

        String statement = this.sql.outboxClaimHeads(forIssuer, claim.excludedOwners().size(), claim.limit());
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
            return withoutOwnersClaimedElsewhere(claim, this.jdbc.query(this.sql.outboxSelectClaimedBy(),
                    JdbcSsfOutboxStore::entry, claim.kind(), claim.token(), until), now);
        }
        List<SsfOutboxEntry> claimed = new ArrayList<>();
        for (String id : this.jdbc.query(this.sql.outboxSelectHeads(forIssuer, claim.excludedOwners().size()),
                claim.limit(), (row) -> row.getString(1), args.toArray())) {
            if (update(this.sql.outboxClaim(), claim.token(), until, id, claim.kind(), now, now) == 1) {
                find(id).ifPresent(claimed::add);
            }
        }
        return withoutOwnersClaimedElsewhere(claim, claimed, now);
    }

    /**
     * Gives back what was claimed of an owner another claim has taken an entry of at the
     * same time. Two claims can take different entries of one owner when an entry that
     * was put off becomes due between their reads: each saw another oldest entry, and
     * neither saw the claim of the other. So a claim looks again once its own is stored.
     * Of two claims at least the one that was stored later sees the other, and whoever
     * sees another one yields; if both do, the owner waits for the next claim, where its
     * oldest due entry is the only one that can be taken.
     */
    private List<SsfOutboxEntry> withoutOwnersClaimedElsewhere(SsfOutboxClaim claim, List<SsfOutboxEntry> claimed,
            long now) {
        if (claimed.isEmpty()) {
            return claimed;
        }
        Set<String> busy;
        try {
            // a database that locks what a statement reads may end this one to break a
            // deadlock with the claims of other nodes (seen on SQL Server)
            busy = new HashSet<>(retrying(() -> this.jdbc.query(this.sql.outboxSelectBusyOwners(),
                    (row) -> row.getString(1), claim.kind(), claim.token(), now)));
        }
        catch (SsfJdbcException ex) {
            // not known who else has claimed: nothing of this claim is delivered
            logger.warn("Could not see what other nodes claimed of the outbox, trying again with the next round: "
                    + ex.getMessage());
            releaseClaims(claimed.stream().map(SsfOutboxEntry::id).toList(), claim.token());
            return List.of();
        }
        if (busy.isEmpty()) {
            return claimed;
        }
        List<SsfOutboxEntry> kept = new ArrayList<>();
        List<String> yielded = new ArrayList<>();
        for (SsfOutboxEntry entry : claimed) {
            if (busy.contains(ownerKey(entry.ownedBy()))) {
                yielded.add(entry.id());
            }
            else {
                kept.add(entry);
            }
        }
        if (!yielded.isEmpty()) {
            releaseClaims(yielded, claim.token());
            logger.debug("Gave back " + yielded.size()
                    + " entries of owners another node claimed an entry of at the same time");
        }
        return kept;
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
        return first(this.jdbc.query(this.sql.outboxSelectClaimed(), JdbcSsfOutboxStore::entry, id, token));
    }

    @Override
    public Optional<SsfOutboxEntry> markDelivered(String id, String token) {
        return settle(id, token, this.sql.outboxMarkDelivered(), now());
    }

    @Override
    public Optional<SsfOutboxEntry> recordFailure(String id, String token, Instant nextAttemptAt, String error) {
        SsfAssert.notNull(nextAttemptAt, "nextAttemptAt must not be null");
        return settle(id, token, this.sql.outboxRecordFailure(), nextAttemptAt.toEpochMilli(), truncate(error));
    }

    @Override
    public Optional<SsfOutboxEntry> defer(String id, String token, Instant notBefore, String reason) {
        SsfAssert.notNull(notBefore, "notBefore must not be null");
        return settle(id, token, this.sql.outboxDefer(), notBefore.toEpochMilli(), truncate(reason));
    }

    @Override
    public Optional<SsfOutboxEntry> markDeadLetter(String id, String token, String error, boolean attempted,
            DeadLetterCause cause) {
        SsfAssert.notNull(cause, "cause must not be null");
        return settle(id, token, this.sql.outboxMarkDeadLetter(), attempted ? 1 : 0, truncate(error), cause.name(),
                now());
    }

    /**
     * Settles an entry if it is still pending and held by the tick: a lease that ran out
     * does not matter as long as nobody else took the entry.
     */
    private Optional<SsfOutboxEntry> settle(String id, String token, String statement, Object... values) {
        List<Object> args = new ArrayList<>(List.of(values));
        args.add(id);
        args.add(token);
        int settled = update(statement, args.toArray());
        return (settled == 1) ? find(id) : Optional.empty();
    }

    @Override
    public int releaseClaims(Collection<String> ids, String token) {
        SsfAssert.notNull(ids, "ids must not be null");
        int released = 0;
        for (String id : ids) {
            released += update(this.sql.outboxReleaseClaim(), id, token);
        }
        return released;
    }

    @Override
    public int hold(SsfOutboxOwner owner, Collection<String> exceptTypes) {
        SsfAssert.notNull(owner, "owner must not be null");
        SsfAssert.notNull(exceptTypes, "exceptTypes must not be null");
        List<Object> args = new ArrayList<>(List.of(owner.kind(), ownerKey(owner), now()));
        args.addAll(exceptTypes);
        return update(this.sql.outboxHold(exceptTypes.size()), args.toArray());
    }

    @Override
    public int release(SsfOutboxOwner owner) {
        return update(this.sql.outboxRelease(), now(), owner.kind(), ownerKey(owner));
    }

    @Override
    public int discardQueued(SsfOutboxOwner owner, Collection<String> exceptTypes) {
        return update(this.sql.outboxDiscardQueued(exceptTypes.size()), ofOwner(owner, exceptTypes));
    }

    /**
     * The parameters of a statement about the entries of an owner but for some types.
     */
    private static Object[] ofOwner(SsfOutboxOwner owner, Collection<String> exceptTypes) {
        SsfAssert.notNull(owner, "owner must not be null");
        SsfAssert.notNull(exceptTypes, "exceptTypes must not be null");
        List<Object> args = new ArrayList<>(List.of(owner.kind(), ownerKey(owner)));
        args.addAll(exceptTypes);
        return args.toArray();
    }

    @Override
    public int changeKind(SsfOutboxOwner owner, String kind) {
        SsfAssert.notNull(owner, "owner must not be null");
        SsfAssert.hasText(kind, "kind must not be empty");
        if (owner.kind().equals(kind)) {
            return 0;
        }
        return update(this.sql.outboxChangeKind(), kind, owner.kind(), ownerKey(owner), now());
    }

    @Override
    public int handOver(SsfOutboxOwner owner, String kind) {
        SsfAssert.notNull(owner, "owner must not be null");
        SsfAssert.hasText(kind, "kind must not be empty");
        if (owner.kind().equals(kind)) {
            return 0;
        }
        return update(this.sql.outboxHandOver(), kind, owner.kind(), ownerKey(owner));
    }

    @Override
    public List<SsfOutboxEntry> findPending(SsfOutboxOwner owner, int limit) {
        SsfAssert.notNull(owner, "owner must not be null");
        if (limit <= 0) {
            return List.of();
        }
        return this.jdbc.query(this.sql.outboxSelectPending(), limit, JdbcSsfOutboxStore::entry, owner.kind(),
                ownerKey(owner));
    }

    @Override
    public long count(SsfOutboxOwner owner, SsfOutboxStatus status) {
        SsfAssert.notNull(owner, "owner must not be null");
        SsfAssert.notNull(status, "status must not be null");
        return this.jdbc
            .query(this.sql.outboxCount(), (row) -> row.getLong(1), owner.kind(), ownerKey(owner), status.name())
            .getFirst();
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
            if (update(this.sql.outboxAcknowledge(), now, dedupKey(owner, correlationId), owner.kind()) == 1) {
                acknowledged.add(correlationId);
            }
        }
        return acknowledged;
    }

    @Override
    public List<SsfOutboxEntry> reject(SsfOutboxOwner owner, Map<String, String> reasons) {
        SsfAssert.notNull(owner, "owner must not be null");
        List<SsfOutboxEntry> rejected = new ArrayList<>();
        if (reasons == null) {
            return rejected;
        }
        reasons.forEach((correlationId, reason) -> {
            String dedupKey = dedupKey(owner, correlationId);
            if (update(this.sql.outboxReject(), truncate(reason), now(), dedupKey, owner.kind()) == 1) {
                findByDedupKey(dedupKey).ifPresent(rejected::add);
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
        List<Object> args = new ArrayList<>(List.of(kind, createdBefore.toEpochMilli(), now));
        if (issuer != null) {
            args.add(SsfJdbcKeys.of(issuer));
        }
        List<SsfOutboxEntry> expired = new ArrayList<>();
        for (String id : this.jdbc.query(this.sql.outboxSelectExpired(issuer != null), limit, (row) -> row.getString(1),
                args.toArray())) {
            if (update(this.sql.outboxExpire(), truncate(reason), now, id, createdBefore.toEpochMilli(), now) == 1) {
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
        List<Object> args = new ArrayList<>(List.of(kind, status.name(), before.toEpochMilli()));
        if (issuer != null) {
            args.add(SsfJdbcKeys.of(issuer));
        }
        return update(this.sql.outboxPurge(issuer != null), args.toArray());
    }

    @Override
    public int requeue(String kind, Collection<String> ids) {
        SsfAssert.hasText(kind, "kind must not be empty");
        SsfAssert.notNull(ids, "ids must not be null");
        long now = now();
        int requeued = 0;
        for (String id : ids) {
            requeued += update(this.sql.outboxRequeue(), now, now, id, kind);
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
        if (issuer != null) {
            args.add(SsfJdbcKeys.of(issuer));
        }
        return this.jdbc.query(this.sql.outboxSelectByStatus(issuer != null), limit, JdbcSsfOutboxStore::entry,
                args.toArray());
    }

    @Override
    public int delete(String kind, Collection<String> ids) {
        SsfAssert.hasText(kind, "kind must not be empty");
        SsfAssert.notNull(ids, "ids must not be null");
        int deleted = 0;
        for (String id : ids) {
            deleted += update(this.sql.outboxDelete(), id, kind);
        }
        return deleted;
    }

    @Override
    public Map<SsfOutboxStatus, Long> countByStatus(String kind, String issuer) {
        SsfAssert.hasText(kind, "kind must not be empty");
        List<Object> args = new ArrayList<>(List.of(kind));
        if (issuer != null) {
            args.add(SsfJdbcKeys.of(issuer));
        }
        Map<SsfOutboxStatus, Long> counts = new EnumMap<>(SsfOutboxStatus.class);
        this.jdbc
            .query(this.sql.outboxCountByStatus(issuer != null),
                    (row) -> Map.entry(SsfOutboxStatus.valueOf(row.getString(1)), row.getLong(2)), args.toArray())
            .forEach((count) -> counts.put(count.getKey(), count.getValue()));
        return counts;
    }

    /**
     * Runs a statement of the store, again if the database ended it to break a deadlock:
     * it undid that one statement, and running it again is what it asks for. Statements
     * of several drainers can wait for each other where a database locks the rows a
     * statement reads.
     */
    private int update(String sql, Object... args) {
        return retrying(() -> this.jdbc.update(sql, args));
    }

    private <T> T retrying(Supplier<T> statement) {
        for (int attempt = 1;; attempt++) {
            try {
                return statement.get();
            }
            catch (SsfJdbcDuplicateKeyException ex) {
                throw ex;
            }
            catch (SsfJdbcException ex) {
                if (attempt >= DEADLOCK_ATTEMPTS || !isDeadlock(ex)) {
                    throw ex;
                }
                logger.debug("A statement of the outbox was ended to break a deadlock, running it again");
                try {
                    Thread.sleep(10L * attempt + random.nextInt(20));
                }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw ex;
                }
            }
        }
    }

    /**
     * SQLSTATE class 40 is a transaction that was rolled back, 40001 because of a
     * deadlock or a serialization failure (ISO/IEC 9075, MySQL, MariaDB, PostgreSQL, SQL
     * Server); Oracle reports ORA-00060 under 61000.
     */
    static boolean isDeadlock(SsfJdbcException ex) {
        String state = ex.getSqlState();
        if (state != null) {
            return state.startsWith("40") || state.equals("61000");
        }
        // an implementation of the operations that does not pass the state on
        String message = String.valueOf(ex.getMessage()).toLowerCase(java.util.Locale.ROOT);
        return message.contains("deadlock");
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
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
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
            .deadLetterCause(deadLetterCause(row.getString("DEAD_LETTER_CAUSE")))
            .createdAt(instant(row, "CREATED_AT"))
            .settledAt(instant(row, "SETTLED_AT"))
            .claim(claimToken, instant(row, "CLAIMED_UNTIL"))
            .build();
    }

    /**
     * The cause as the store wrote it; none for a value a later version wrote and this
     * one does not know.
     */
    private static DeadLetterCause deadLetterCause(String name) {
        if (name == null) {
            return null;
        }
        try {
            return DeadLetterCause.valueOf(name);
        }
        catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        long millis = row.getLong(column);
        return row.wasNull() ? null : Instant.ofEpochMilli(millis);
    }

    private static SsfTransmitterJdbcStatements statements(SsfJdbcDialect dialect, String tablePrefix) {
        SsfAssert.notNull(dialect, "dialect must not be null");
        return dialect.statements(tablePrefix);
    }

}
