package org.easyssf.receiver.revocation;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.easyssf.core.support.SsfAssert;

/**
 * {@link SsfTokenRevocationStore} that keeps revocations in memory for a fixed time. Its
 * content is lost on restart and not shared between instances.
 *
 * <p>
 * An expired revocation is no longer answered from the moment it expires. It is removed
 * from memory with a revocation that follows, at most once a minute: going through all
 * revocations with every new one would make a burst of them slow.
 */
public class InMemorySsfTokenRevocationStore implements SsfTokenRevocationStore {

    private final Map<Key, Instant> sessionExpirations = new ConcurrentHashMap<>();

    private final Map<Key, SubjectRevocation> subjectRevocations = new ConcurrentHashMap<>();

    private static final Duration MAX_CLEANUP_INTERVAL = Duration.ofMinutes(1);

    private final Duration ttl;

    private final Duration cleanupInterval;

    private final Clock clock;

    /** racy on purpose: two threads that both clean up do no harm */
    private volatile Instant nextCleanup;

    /**
     * @param ttl how long a revocation is remembered, at least the maximum access token
     * lifetime
     */
    public InMemorySsfTokenRevocationStore(Duration ttl) {
        this(ttl, Clock.systemUTC());
    }

    public InMemorySsfTokenRevocationStore(Duration ttl, Clock clock) {
        SsfAssert.isTrue(ttl != null && ttl.isPositive(), "ttl must be positive");
        SsfAssert.notNull(clock, "clock must not be null");
        this.ttl = ttl;
        this.cleanupInterval = (ttl.compareTo(MAX_CLEANUP_INTERVAL) < 0) ? ttl : MAX_CLEANUP_INTERVAL;
        this.clock = clock;
        this.nextCleanup = clock.instant().plus(this.cleanupInterval);
    }

    @Override
    public void revokeSession(String issuer, String sessionId) {
        Instant now = this.clock.instant();
        removeExpired(now);
        this.sessionExpirations.put(new Key(issuer, sessionId), now.plus(this.ttl));
    }

    @Override
    public void revokeSubject(String issuer, String subject, Instant revokedAt) {
        Instant now = this.clock.instant();
        removeExpired(now);
        SubjectRevocation revocation = new SubjectRevocation(revokedAt, now.plus(this.ttl));
        this.subjectRevocations.merge(new Key(issuer, subject), revocation,
                (existing, added) -> merge(existing, added, now));
    }

    @Override
    public boolean isSessionRevoked(String issuer, String sessionId) {
        Instant expiresAt = this.sessionExpirations.get(new Key(issuer, sessionId));
        return expiresAt != null && expiresAt.isAfter(this.clock.instant());
    }

    @Override
    public Instant getSubjectRevokedAt(String issuer, String subject) {
        SubjectRevocation revocation = this.subjectRevocations.get(new Key(issuer, subject));
        return (revocation != null && revocation.expiresAt().isAfter(this.clock.instant())) ? revocation.revokedAt()
                : null;
    }

    /**
     * @return the number of revocations in memory, the expired ones that were not removed
     * yet included
     */
    int size() {
        return this.sessionExpirations.size() + this.subjectRevocations.size();
    }

    private void removeExpired(Instant now) {
        if (now.isBefore(this.nextCleanup)) {
            return;
        }
        this.nextCleanup = now.plus(this.cleanupInterval);
        this.sessionExpirations.values().removeIf((expiresAt) -> !expiresAt.isAfter(now));
        this.subjectRevocations.values().removeIf((revocation) -> !revocation.expiresAt().isAfter(now));
    }

    /**
     * Decides what the store keeps for a subject that has a revocation and is revoked
     * again. By default the later time of revocation with the expiry of the new one: an
     * event delivered late must not shorten a more recent revocation. A revocation that
     * is expired does not count; it is only still there because expired ones are not
     * removed with every revocation.
     * @param existing the revocation of the subject in the store, which may be expired
     * @param added the new revocation
     * @param now the time of the new revocation, to tell whether the existing one is
     * expired
     * @return the revocation to keep
     */
    protected SubjectRevocation merge(SubjectRevocation existing, SubjectRevocation added, Instant now) {
        boolean existingCounts = existing.expiresAt().isAfter(now) && existing.revokedAt().isAfter(added.revokedAt());
        return existingCounts ? new SubjectRevocation(existing.revokedAt(), added.expiresAt()) : added;
    }

    /**
     * The revocation of a subject.
     *
     * @param revokedAt the time up to which the tokens of the subject are revoked
     * @param expiresAt when the store forgets the revocation
     */
    protected record SubjectRevocation(
            Instant revokedAt,
            Instant expiresAt
    ) {
    }

    private record Key(
            String issuer,
            String id
    ) {
    }

}
