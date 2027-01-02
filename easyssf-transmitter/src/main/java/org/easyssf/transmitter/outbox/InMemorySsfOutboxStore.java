package org.easyssf.transmitter.outbox;

import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.outbox.SsfOutboxListener.DeadLetterCause;

/**
 * Keeps the outbox in memory: what was not delivered is lost when the process ends, and
 * an entry is not tied to the transaction that caused it. Every operation looks at all
 * entries, which is fine for a test and a demonstration and nothing else.
 */
public class InMemorySsfOutboxStore implements SsfOutboxStore {

    /** a lock rather than synchronized, which pins virtual threads before JDK 24 */
    private final ReentrantLock lock = new ReentrantLock();

    /** by identifier, in the order they were queued */
    private final Map<String, SsfOutboxEntry> entries = new LinkedHashMap<>();

    /** the identifier of the entry an owner has for a correlation identifier */
    private final Map<Key, String> byCorrelationId = new HashMap<>();

    private final InstantSource clock;

    public InMemorySsfOutboxStore() {
        this(InstantSource.system());
    }

    /**
     * @param clock tells the time, for a test that lets it pass
     */
    public InMemorySsfOutboxStore(InstantSource clock) {
        SsfAssert.notNull(clock, "clock must not be null");
        this.clock = clock;
    }

    @Override
    public Optional<SsfOutboxEntry> find(SsfOutboxOwner owner, String correlationId) {
        SsfAssert.notNull(owner, "owner must not be null");
        this.lock.lock();
        try {
            String id = this.byCorrelationId.get(Key.of(owner, correlationId));
            return Optional.ofNullable((id != null) ? this.entries.get(id) : null);
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public Optional<SsfOutboxEntry> enqueueIfAbsent(SsfOutboxEntry entry) {
        SsfAssert.notNull(entry, "entry must not be null");
        SsfAssert.isTrue(entry.status().isQueued(), "an entry is queued as PENDING or HELD");
        this.lock.lock();
        try {
            Key key = Key.of(entry.ownedBy(), entry.correlationId());
            String existing = this.byCorrelationId.get(key);
            if (existing != null) {
                return Optional.empty();
            }
            Instant now = this.clock.instant();
            SsfOutboxEntry stored = entry.toBuilder()
                .id(UUID.randomUUID().toString())
                .attempts(0)
                .createdAt(now)
                .nextAttemptAt((entry.nextAttemptAt() != null && entry.nextAttemptAt().isAfter(now))
                        ? entry.nextAttemptAt() : now)
                .settledAt(null)
                .lastError(null)
                .deadLetterCause(null)
                .claim(null, null)
                .build();
            this.entries.put(stored.id(), stored);
            this.byCorrelationId.put(key, stored.id());
            return Optional.of(stored);
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public Optional<SsfOutboxEntry> find(String id) {
        this.lock.lock();
        try {
            return Optional.ofNullable(this.entries.get(id));
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public List<SsfOutboxEntry> claimDue(SsfOutboxClaim claim) {
        SsfAssert.notNull(claim, "claim must not be null");
        this.lock.lock();
        try {
            Instant now = this.clock.instant();
            // the owners another tick delivers to right now
            Set<SsfOutboxOwner> busy = new HashSet<>();
            for (SsfOutboxEntry entry : this.entries.values()) {
                if (isClaimed(entry, now) && !claim.token().equals(entry.claimToken())) {
                    busy.add(entry.ownedBy());
                }
            }
            Map<SsfOutboxOwner, List<SsfOutboxEntry>> due = new LinkedHashMap<>();
            for (SsfOutboxEntry entry : this.entries.values()) {
                if (entry.kind().equals(claim.kind()) && matches(claim.issuer(), entry)
                        && entry.status() == SsfOutboxStatus.PENDING && !entry.nextAttemptAt().isAfter(now)
                        && !isClaimed(entry, now) && !busy.contains(entry.ownedBy())) {
                    due.computeIfAbsent(entry.ownedBy(), (owner) -> new ArrayList<>()).add(entry);
                }
            }
            List<SsfOutboxEntry> chosen;
            if (claim.headsOnly()) {
                // of every owner its oldest due entry, and nothing of an owner with an
                // entry under way, whoever has it
                Set<SsfOutboxOwner> underWay = new HashSet<>();
                for (SsfOutboxEntry entry : this.entries.values()) {
                    if (isClaimed(entry, now)) {
                        underWay.add(entry.ownedBy());
                    }
                }
                due.keySet().removeIf((owner) -> underWay.contains(owner) || claim.excludedOwners().contains(owner));
                chosen = due.values().stream().map((entries) -> entries.get(0)).limit(claim.limit()).toList();
            }
            else {
                chosen = (claim.perOwnerLimit() > 0) ? ownerByOwner(due, claim.limit(), claim.perOwnerLimit())
                        : oldest(due, claim.limit());
            }
            List<SsfOutboxEntry> claimed = new ArrayList<>();
            for (SsfOutboxEntry entry : chosen) {
                SsfOutboxEntry held = entry.toBuilder().claim(claim.token(), now.plus(claim.lease())).build();
                this.entries.put(held.id(), held);
                claimed.add(held);
            }
            return claimed;
        }
        finally {
            this.lock.unlock();
        }
    }

    private List<SsfOutboxEntry> oldest(Map<SsfOutboxOwner, List<SsfOutboxEntry>> due, int limit) {
        // the map of all entries is in the order they were queued, so are the lists
        Set<String> wanted = new HashSet<>();
        due.values().forEach((entries) -> entries.forEach((entry) -> wanted.add(entry.id())));
        List<SsfOutboxEntry> chosen = new ArrayList<>();
        for (SsfOutboxEntry entry : this.entries.values()) {
            if (chosen.size() == limit) {
                break;
            }
            if (wanted.contains(entry.id())) {
                chosen.add(entry);
            }
        }
        return chosen;
    }

    private static List<SsfOutboxEntry> ownerByOwner(Map<SsfOutboxOwner, List<SsfOutboxEntry>> due, int limit,
            int perOwnerLimit) {
        // the owners are in the order of their oldest entry; go round until the batch is
        // full or nothing is left
        List<Iterator<SsfOutboxEntry>> owners = due.values().stream().map(List::iterator).toList();
        List<SsfOutboxEntry> chosen = new ArrayList<>();
        boolean took = true;
        while (took && chosen.size() < limit) {
            took = false;
            for (Iterator<SsfOutboxEntry> owner : owners) {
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
        this.lock.lock();
        try {
            return Optional.ofNullable(claimed(id, token));
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public Optional<SsfOutboxEntry> markDelivered(String id, String token) {
        return settle(id, token,
                (entry) -> entry.toBuilder()
                    .status(SsfOutboxStatus.DELIVERED)
                    .attempts(entry.attempts() + 1)
                    .settledAt(this.clock.instant())
                    .lastError(null));
    }

    @Override
    public Optional<SsfOutboxEntry> recordFailure(String id, String token, Instant nextAttemptAt, String error) {
        SsfAssert.notNull(nextAttemptAt, "nextAttemptAt must not be null");
        return settle(id, token,
                (entry) -> entry.toBuilder()
                    .attempts(entry.attempts() + 1)
                    .nextAttemptAt(nextAttemptAt)
                    .lastError(error));
    }

    @Override
    public Optional<SsfOutboxEntry> defer(String id, String token, Instant notBefore, String reason) {
        SsfAssert.notNull(notBefore, "notBefore must not be null");
        return settle(id, token, (entry) -> entry.toBuilder().nextAttemptAt(notBefore).lastError(reason));
    }

    @Override
    public Optional<SsfOutboxEntry> markDeadLetter(String id, String token, String error, boolean attempted,
            DeadLetterCause cause) {
        SsfAssert.notNull(cause, "cause must not be null");
        return settle(id, token,
                (entry) -> entry.toBuilder()
                    .status(SsfOutboxStatus.DEAD_LETTER)
                    .deadLetterCause(cause)
                    .settledAt(this.clock.instant())
                    .attempts(entry.attempts() + (attempted ? 1 : 0))
                    .lastError(error));
    }

    private Optional<SsfOutboxEntry> settle(String id, String token,
            java.util.function.Function<SsfOutboxEntry, SsfOutboxEntry.Builder> transition) {
        this.lock.lock();
        try {
            SsfOutboxEntry entry = claimed(id, token);
            if (entry == null) {
                return Optional.empty();
            }
            SsfOutboxEntry settled = transition.apply(entry).claim(null, null).build();
            this.entries.put(id, settled);
            return Optional.of(settled);
        }
        finally {
            this.lock.unlock();
        }
    }

    /**
     * An entry a tick may settle: an expired lease does not matter as long as nobody else
     * took the entry meanwhile.
     */
    private SsfOutboxEntry claimed(String id, String token) {
        SsfOutboxEntry entry = this.entries.get(id);
        return (entry != null && entry.status() == SsfOutboxStatus.PENDING && token != null
                && token.equals(entry.claimToken())) ? entry : null;
    }

    @Override
    public int releaseClaims(Collection<String> ids, String token) {
        SsfAssert.notNull(ids, "ids must not be null");
        this.lock.lock();
        try {
            int released = 0;
            for (String id : ids) {
                SsfOutboxEntry entry = this.entries.get(id);
                if (entry != null && token != null && token.equals(entry.claimToken())) {
                    this.entries.put(id, entry.toBuilder().claim(null, null).build());
                    released++;
                }
            }
            return released;
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public int hold(SsfOutboxOwner owner, Collection<String> exceptTypes) {
        SsfAssert.notNull(exceptTypes, "exceptTypes must not be null");
        Instant now = this.clock.instant();
        return change(
                ownedBy(owner, SsfOutboxStatus.PENDING)
                    .and((entry) -> !exceptTypes.contains(entry.type()) && !isClaimed(entry, now)),
                (entry) -> entry.toBuilder().status(SsfOutboxStatus.HELD).claim(null, null).build());
    }

    @Override
    public int release(SsfOutboxOwner owner) {
        Instant now = this.clock.instant();
        return change(ownedBy(owner, SsfOutboxStatus.HELD),
                (entry) -> entry.toBuilder().status(SsfOutboxStatus.PENDING).nextAttemptAt(now).build());
    }

    @Override
    public int discardQueued(SsfOutboxOwner owner, Collection<String> exceptTypes) {
        SsfAssert.notNull(owner, "owner must not be null");
        SsfAssert.notNull(exceptTypes, "exceptTypes must not be null");
        this.lock.lock();
        try {
            int discarded = 0;
            for (Iterator<SsfOutboxEntry> all = this.entries.values().iterator(); all.hasNext();) {
                SsfOutboxEntry entry = all.next();
                if (entry.ownedBy().equals(owner) && entry.status().isQueued() && !exceptTypes.contains(entry.type())) {
                    all.remove();
                    this.byCorrelationId.remove(Key.of(owner, entry.correlationId()));
                    discarded++;
                }
            }
            return discarded;
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public int changeKind(SsfOutboxOwner owner, String kind) {
        return changeKind(owner, kind, false);
    }

    @Override
    public int handOver(SsfOutboxOwner owner, String kind) {
        return changeKind(owner, kind, true);
    }

    private int changeKind(SsfOutboxOwner owner, String kind, boolean held) {
        SsfAssert.notNull(owner, "owner must not be null");
        SsfAssert.hasText(kind, "kind must not be empty");
        if (owner.kind().equals(kind)) {
            return 0;
        }
        this.lock.lock();
        try {
            Instant now = this.clock.instant();
            int changed = 0;
            for (SsfOutboxEntry entry : List.copyOf(this.entries.values())) {
                if (entry.ownedBy().equals(owner) && entry.status().isQueued() && (held || !isClaimed(entry, now))) {
                    this.entries.put(entry.id(), entry.toBuilder().kind(kind).claim(null, null).build());
                    changed++;
                }
            }
            return changed;
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public List<SsfOutboxEntry> findPending(SsfOutboxOwner owner, int limit) {
        SsfAssert.notNull(owner, "owner must not be null");
        this.lock.lock();
        try {
            return this.entries.values()
                .stream()
                .filter(ownedBy(owner, SsfOutboxStatus.PENDING))
                .limit(Math.max(limit, 0))
                .toList();
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public long count(SsfOutboxOwner owner, SsfOutboxStatus status) {
        SsfAssert.notNull(owner, "owner must not be null");
        SsfAssert.notNull(status, "status must not be null");
        this.lock.lock();
        try {
            return this.entries.values().stream().filter(ownedBy(owner, status)).count();
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public Set<String> acknowledge(SsfOutboxOwner owner, Collection<String> correlationIds) {
        SsfAssert.notNull(owner, "owner must not be null");
        Map<String, String> none = new LinkedHashMap<>();
        if (correlationIds != null) {
            correlationIds.forEach((correlationId) -> none.put(correlationId, null));
        }
        Instant now = this.clock.instant();
        return settleByOwner(owner, none,
                (entry) -> entry.toBuilder()
                    .status(SsfOutboxStatus.DELIVERED)
                    .settledAt(now)
                    .lastError(null)
                    .claim(null, null)
                    .build());
    }

    @Override
    public List<SsfOutboxEntry> reject(SsfOutboxOwner owner, Map<String, String> reasons) {
        SsfAssert.notNull(owner, "owner must not be null");
        Map<String, String> given = (reasons != null) ? reasons : Map.of();
        Instant now = this.clock.instant();
        List<SsfOutboxEntry> rejected = new ArrayList<>();
        settleByOwner(owner, given, (entry) -> {
            SsfOutboxEntry dead = entry.toBuilder()
                .status(SsfOutboxStatus.DEAD_LETTER)
                .deadLetterCause(DeadLetterCause.RECEIVER_ERROR)
                .settledAt(now)
                .lastError(given.get(entry.correlationId()))
                .claim(null, null)
                .build();
            rejected.add(dead);
            return dead;
        });
        return rejected;
    }

    private Set<String> settleByOwner(SsfOutboxOwner owner, Map<String, String> correlationIds,
            UnaryOperator<SsfOutboxEntry> transition) {
        this.lock.lock();
        try {
            Set<String> settled = new LinkedHashSet<>();
            for (String correlationId : correlationIds.keySet()) {
                String id = this.byCorrelationId.get(Key.of(owner, correlationId));
                SsfOutboxEntry entry = (id != null) ? this.entries.get(id) : null;
                if (entry != null && entry.kind().equals(owner.kind()) && entry.status() == SsfOutboxStatus.PENDING) {
                    this.entries.put(id, transition.apply(entry));
                    settled.add(correlationId);
                }
            }
            return settled;
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public List<SsfOutboxEntry> expireQueued(String kind, String issuer, Instant createdBefore, int limit,
            String reason) {
        SsfAssert.hasText(kind, "kind must not be empty");
        SsfAssert.notNull(createdBefore, "createdBefore must not be null");
        this.lock.lock();
        try {
            Instant now = this.clock.instant();
            List<SsfOutboxEntry> expired = new ArrayList<>();
            for (SsfOutboxEntry entry : List.copyOf(this.entries.values())) {
                if (expired.size() >= limit) {
                    break;
                }
                if (entry.kind().equals(kind) && matches(issuer, entry) && entry.status().isQueued()
                        && entry.createdAt().isBefore(createdBefore) && !isClaimed(entry, now)) {
                    SsfOutboxEntry dead = entry.toBuilder()
                        .status(SsfOutboxStatus.DEAD_LETTER)
                        .deadLetterCause(DeadLetterCause.PENDING_MAX_AGE)
                        .settledAt(now)
                        .lastError(reason)
                        .claim(null, null)
                        .build();
                    this.entries.put(dead.id(), dead);
                    expired.add(dead);
                }
            }
            return expired;
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public int purge(String kind, String issuer, SsfOutboxStatus status, Instant before) {
        SsfAssert.hasText(kind, "kind must not be empty");
        SsfAssert.isTrue(status != null && SsfOutboxStatus.TERMINAL.contains(status),
                "only DELIVERED and DEAD_LETTER entries are purged");
        SsfAssert.notNull(before, "before must not be null");
        this.lock.lock();
        try {
            int purged = 0;
            for (Iterator<SsfOutboxEntry> all = this.entries.values().iterator(); all.hasNext();) {
                SsfOutboxEntry entry = all.next();
                Instant since = entry.settledAt();
                if (entry.kind().equals(kind) && matches(issuer, entry) && entry.status() == status && since != null
                        && since.isBefore(before)) {
                    all.remove();
                    this.byCorrelationId.remove(Key.of(entry.ownedBy(), entry.correlationId()));
                    purged++;
                }
            }
            return purged;
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public int requeue(String kind, Collection<String> ids) {
        SsfAssert.hasText(kind, "kind must not be empty");
        SsfAssert.notNull(ids, "ids must not be null");
        Set<String> wanted = Set.copyOf(ids);
        Instant now = this.clock.instant();
        return change(
                (entry) -> wanted.contains(entry.id()) && entry.kind().equals(kind)
                        && SsfOutboxStatus.TERMINAL.contains(entry.status()),
                (entry) -> entry.toBuilder()
                    .status(SsfOutboxStatus.PENDING)
                    .attempts(0)
                    .createdAt(now)
                    .nextAttemptAt(now)
                    .settledAt(null)
                    .lastError(null)
                    .deadLetterCause(null)
                    .claim(null, null)
                    .build());
    }

    @Override
    public List<SsfOutboxEntry> findByStatus(String kind, String issuer, SsfOutboxStatus status, int limit) {
        SsfAssert.hasText(kind, "kind must not be empty");
        SsfAssert.notNull(status, "status must not be null");
        this.lock.lock();
        try {
            return this.entries.values()
                .stream()
                .filter((entry) -> entry.kind().equals(kind) && matches(issuer, entry) && entry.status() == status)
                .limit(Math.max(limit, 0))
                .toList();
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public int delete(String kind, Collection<String> ids) {
        SsfAssert.hasText(kind, "kind must not be empty");
        SsfAssert.notNull(ids, "ids must not be null");
        this.lock.lock();
        try {
            int deleted = 0;
            for (String id : ids) {
                SsfOutboxEntry entry = this.entries.get(id);
                if (entry != null && entry.kind().equals(kind)) {
                    this.entries.remove(id);
                    this.byCorrelationId.remove(Key.of(entry.ownedBy(), entry.correlationId()));
                    deleted++;
                }
            }
            return deleted;
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public Map<SsfOutboxStatus, Long> countByStatus(String kind, String issuer) {
        SsfAssert.hasText(kind, "kind must not be empty");
        this.lock.lock();
        try {
            Map<SsfOutboxStatus, Long> counts = new EnumMap<>(SsfOutboxStatus.class);
            for (SsfOutboxEntry entry : this.entries.values()) {
                if (entry.kind().equals(kind) && matches(issuer, entry)) {
                    counts.merge(entry.status(), 1L, Long::sum);
                }
            }
            return counts;
        }
        finally {
            this.lock.unlock();
        }
    }

    private int change(Predicate<SsfOutboxEntry> which, UnaryOperator<SsfOutboxEntry> transition) {
        this.lock.lock();
        try {
            int changed = 0;
            for (SsfOutboxEntry entry : List.copyOf(this.entries.values())) {
                if (which.test(entry)) {
                    this.entries.put(entry.id(), transition.apply(entry));
                    changed++;
                }
            }
            return changed;
        }
        finally {
            this.lock.unlock();
        }
    }

    private static Predicate<SsfOutboxEntry> ownedBy(SsfOutboxOwner owner, SsfOutboxStatus status) {
        SsfAssert.notNull(owner, "owner must not be null");
        return (entry) -> entry.status() == status && entry.ownedBy().equals(owner);
    }

    private static boolean matches(String issuer, SsfOutboxEntry entry) {
        return issuer == null || Objects.equals(issuer, entry.issuer());
    }

    private static boolean isClaimed(SsfOutboxEntry entry, Instant now) {
        return entry.claimToken() != null && entry.claimedUntil() != null && entry.claimedUntil().isAfter(now);
    }

    /**
     * An owner has one entry for a correlation identifier whatever its kind.
     */
    private record Key(
            String issuer,
            String owner,
            String correlationId
    ) {

        static Key of(SsfOutboxOwner owner, String correlationId) {
            return new Key(owner.issuer(), owner.name(), correlationId);
        }

    }

}
