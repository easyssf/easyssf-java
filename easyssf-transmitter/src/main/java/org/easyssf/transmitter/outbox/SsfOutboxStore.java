package org.easyssf.transmitter.outbox;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.easyssf.transmitter.outbox.SsfOutboxListener.DeadLetterCause;

/**
 * The outbox of a transmitter: what has to reach a destination, kept until it did or will
 * not. Push delivery works through it with a {@link SsfOutboxDrainer drainer}, poll
 * delivery reads it when the receiver asks.
 *
 * <p>
 * Every method is one unit of work of its own: it is complete when it returns and leaves
 * nothing locked. Only {@link #enqueue(SsfOutboxEntry)} may take part in a transaction of
 * the caller, so that an event is queued if and only if what caused it was stored. That
 * is what makes an implementation on a database a transactional outbox.
 *
 * <p>
 * A drainer holds entries by a claim, not by a lock: {@link #claimDue(SsfOutboxClaim)}
 * marks them with the token of a tick and a time until which they are that tick's. The
 * methods that settle an entry take the token and do nothing if the entry does not carry
 * it any more, because the lease ran out and another tick took the entry, or because it
 * was held, discarded or requeued meanwhile. Delivery is at least once: an entry that was
 * delivered by a tick that could not record it is delivered again.
 *
 * <p>
 * An implementation needs random access to entries and is a database or a map. A system
 * that is a log, such as Kafka, takes the place of the outbox as a whole instead:
 * {@link org.easyssf.transmitter.delivery.SsfSetDelivery}.
 */
public interface SsfOutboxStore {

    /**
     * Queues an entry, unless its owner has one with the same correlation identifier
     * already: queueing is idempotent, whatever the status and the kind of the entry that
     * exists. A SET is queued once for a stream, pushed or polled.
     * @param entry the entry, {@link SsfOutboxStatus#PENDING} or
     * {@link SsfOutboxStatus#HELD}
     * @return the entry as it is stored, with its identifier; the one that existed
     * already if there was one
     */
    default SsfOutboxEntry enqueue(SsfOutboxEntry entry) {
        return enqueueIfAbsent(entry).orElseGet(() -> find(entry.ownedBy(), entry.correlationId())
            .orElseThrow(() -> new IllegalStateException("The entry was neither stored nor is it there")));
    }

    /**
     * Queues an entry and says whether it did, see {@link #enqueue(SsfOutboxEntry)}: of
     * two callers that queue the same entry at the same moment one is told that it did.
     * @param entry the entry, {@link SsfOutboxStatus#PENDING} or
     * {@link SsfOutboxStatus#HELD}
     * @return the entry as it is stored, with its identifier; empty if its owner had one
     * with the same correlation identifier already, and nothing was stored
     */
    Optional<SsfOutboxEntry> enqueueIfAbsent(SsfOutboxEntry entry);

    /**
     * @param owner the owner; its kind does not matter, as {@link #enqueue} takes an
     * entry once for an owner whatever its kind
     * @param correlationId the correlation identifier of an entry
     * @return the entry the owner has with that correlation identifier, whatever its
     * status, empty if there is none
     */
    Optional<SsfOutboxEntry> find(SsfOutboxOwner owner, String correlationId);

    /**
     * @param id the identifier of an entry
     * @return the entry, empty if there is none
     */
    Optional<SsfOutboxEntry> find(String id);

    // -- what a drainer does

    /**
     * Claims entries that are due: {@link SsfOutboxStatus#PENDING}, their time come and
     * not held by a claim that is still valid. No entry is claimed of an owner one of
     * whose entries another tick holds, so that the entries of an owner are delivered by
     * one tick at a time.
     *
     * <p>
     * A claim for {@linkplain SsfOutboxClaim#headsOnly() heads only} takes the oldest due
     * entry of each owner, and nothing of an owner that has an entry under a valid claim,
     * whoever made it. Such a claim has to be safe to make from many places at once: an
     * entry is claimed by one of them only.
     * @param claim what to claim and for how long
     * @return the entries, each carrying the token; those of one owner oldest first
     */
    List<SsfOutboxEntry> claimDue(SsfOutboxClaim claim);

    /**
     * @param id the identifier of an entry
     * @param token the token of a tick
     * @return the entry if it is still pending and held by that tick, read anew
     */
    Optional<SsfOutboxEntry> findClaimed(String id, String token);

    /**
     * Records that an entry was delivered and counts the attempt.
     * @return the entry as it is now, empty if it was not that tick's any more
     */
    Optional<SsfOutboxEntry> markDelivered(String id, String token);

    /**
     * Records a failed attempt, counts it, and makes the entry due again later.
     * @param nextAttemptAt from when on it is due again
     * @param error what went wrong
     * @return the entry as it is now, empty if it was not that tick's any more
     */
    Optional<SsfOutboxEntry> recordFailure(String id, String token, Instant nextAttemptAt, String error);

    /**
     * Makes an entry due again later without counting an attempt: nothing was tried.
     * @param notBefore from when on it is due again
     * @param reason why it was put off
     * @return the entry as it is now, empty if it was not that tick's any more
     */
    Optional<SsfOutboxEntry> defer(String id, String token, Instant notBefore, String reason);

    /**
     * Gives an entry up because its destination refused it, see
     * {@link #markDeadLetter(String, String, String, boolean, DeadLetterCause)}.
     */
    default Optional<SsfOutboxEntry> markDeadLetter(String id, String token, String error, boolean attempted) {
        return markDeadLetter(id, token, error, attempted, DeadLetterCause.HANDLER);
    }

    /**
     * Gives an entry up: it becomes a {@link SsfOutboxStatus#DEAD_LETTER}.
     * @param error why, in words
     * @param attempted whether a delivery was tried, which is counted then
     * @param cause why, as the value the entry keeps
     * ({@link SsfOutboxEntry#deadLetterCause()})
     * @return the entry as it is now, empty if it was not that tick's any more
     */
    Optional<SsfOutboxEntry> markDeadLetter(String id, String token, String error, boolean attempted,
            DeadLetterCause cause);

    /**
     * Hands entries back that a tick claimed and did not get to: they are due as before.
     * @param ids the identifiers of the entries
     * @param token the token of the tick
     * @return how many were handed back
     */
    int releaseClaims(Collection<String> ids, String token);

    // -- what happens to the entries of an owner

    /**
     * Holds what is pending for an owner: its stream was paused. An entry a tick holds
     * stays pending and that tick's, as for {@link #changeKind(SsfOutboxOwner, String)}:
     * a push that is under way is noted when it is over, and the SET is not pushed again
     * when the stream is enabled. If the push fails, the attempt counts as any other: the
     * entry is put off for as long as the stream is paused, by whoever delivers it, or
     * given up if that was its last attempt.
     * @return how many entries are held now that were not
     */
    default int hold(SsfOutboxOwner owner) {
        return hold(owner, Set.of());
    }

    /**
     * Holds what is pending for an owner, but for entries of some types: its stream was
     * paused, and what tells the receiver so still has to reach it. An entry a tick holds
     * stays pending, see {@link #hold(SsfOutboxOwner)}.
     * @param exceptTypes the {@link SsfOutboxEntry#type() types} of the entries that stay
     * pending
     * @return how many entries are held now that were not
     */
    int hold(SsfOutboxOwner owner, Collection<String> exceptTypes);

    /**
     * Makes what is held for an owner pending and due again, in the order it was queued:
     * its stream was enabled.
     * @return how many entries were released
     */
    int release(SsfOutboxOwner owner);

    /**
     * Removes what waits for an owner, pending or held: its stream was deleted.
     * @return how many entries were removed
     */
    default int discardQueued(SsfOutboxOwner owner) {
        return discardQueued(owner, Set.of());
    }

    /**
     * Removes what waits for an owner, pending or held, but for entries of some types:
     * its stream was disabled, and what tells the receiver so still has to reach it.
     * @param exceptTypes the {@link SsfOutboxEntry#type() types} of the entries that stay
     * @return how many entries were removed
     */
    int discardQueued(SsfOutboxOwner owner, Collection<String> exceptTypes);

    /**
     * Makes what waits for an owner entries of another kind: its stream is delivered in
     * another way now. An entry a tick holds stays as it is and that tick's: a push that
     * is under way is noted when it is over, and the SET is not delivered a second time
     * the other way. If the push fails, the drainer finds the entry for a stream that is
     * not pushed to any more and {@link #handOver(SsfOutboxOwner, String) hands it over}.
     * @param owner the owner, with the kind the entries have
     * @param kind the kind they get
     * @return how many entries were changed
     */
    int changeKind(SsfOutboxOwner owner, String kind);

    /**
     * Makes what waits for an owner entries of another kind as
     * {@link #changeKind(SsfOutboxOwner, String)} does, the entries a tick holds
     * included, which are no tick's afterwards: for the tick that holds an entry and
     * finds that it is not its to deliver.
     * @param owner the owner, with the kind the entries have
     * @param kind the kind they get
     * @return how many entries were changed
     */
    int handOver(SsfOutboxOwner owner, String kind);

    /**
     * Reads what is pending for an owner, whether or not it is due and without claiming
     * it: for a receiver that fetches (RFC 8936).
     * @param limit how many entries to return at most; none for 0
     * @return the entries, oldest first
     */
    List<SsfOutboxEntry> findPending(SsfOutboxOwner owner, int limit);

    /**
     * @return how many entries the owner has in that status
     */
    long count(SsfOutboxOwner owner, SsfOutboxStatus status);

    /**
     * Records that the owner has entries: they are {@link SsfOutboxStatus#DELIVERED}.
     * Only pending entries of that owner are touched; anything else is passed over
     * without a word, so that a receiver learns nothing about entries of others (RFC
     * 8936, section 2.4).
     * @param correlationIds what the owner acknowledges, in any order
     * @return the correlation identifiers of the entries that were pending
     */
    Set<String> acknowledge(SsfOutboxOwner owner, Collection<String> correlationIds);

    /**
     * Records that the owner refuses entries: they become
     * {@link SsfOutboxStatus#DEAD_LETTER}, as it would refuse them again (RFC 8936,
     * section 2.4, {@code setErrs}). Only pending entries of that owner are touched.
     * @param reasons why, by correlation identifier
     * @return the entries that were pending, as they are now
     */
    List<SsfOutboxEntry> reject(SsfOutboxOwner owner, Map<String, String> reasons);

    // -- housekeeping and operation

    /**
     * Gives up entries that waited too long, pending or held and not claimed right now.
     * @param kind the kind of the entries
     * @param issuer the issuer whose entries are meant, {@code null} for every issuer
     * @param createdBefore entries queued before this are too old
     * @param limit how many to give up at most
     * @param reason what to note as their error
     * @return the entries as they are now, {@link SsfOutboxStatus#DEAD_LETTER}
     */
    List<SsfOutboxEntry> expireQueued(String kind, String issuer, Instant createdBefore, int limit, String reason);

    /**
     * Removes entries nothing happens to any more.
     * @param kind the kind of the entries
     * @param issuer the issuer whose entries are meant, {@code null} for every issuer
     * @param status {@link SsfOutboxStatus#DELIVERED} or
     * {@link SsfOutboxStatus#DEAD_LETTER}
     * @param before delivered entries that were delivered before this, dead letters that
     * were queued before this
     * @return how many entries were removed
     */
    int purge(String kind, String issuer, SsfOutboxStatus status, Instant before);

    /**
     * Queues entries anew that were delivered or given up: they are pending, due at once
     * and have no attempts, as if just queued.
     * @param kind the kind of the entries
     * @param ids the identifiers of the entries
     * @return how many were queued anew
     */
    int requeue(String kind, Collection<String> ids);

    /**
     * Reads entries in a status, for whoever operates the transmitter: the entries that
     * were given up, with why.
     * @param kind the kind of the entries
     * @param issuer the issuer whose entries are meant, {@code null} for every issuer
     * @param status the status of the entries
     * @param limit how many entries to return at most; none for 0
     * @return the entries, oldest first
     */
    List<SsfOutboxEntry> findByStatus(String kind, String issuer, SsfOutboxStatus status, int limit);

    /**
     * Removes entries, whatever their status: an operator has looked at them. An entry
     * that is under way is removed as well; its delivery is not recorded then.
     * @param kind the kind of the entries
     * @param ids the identifiers of the entries
     * @return how many were removed
     */
    int delete(String kind, Collection<String> ids);

    /**
     * @param kind the kind of the entries
     * @param issuer the issuer whose entries are meant, {@code null} for every issuer
     * @return how many entries there are in each status; a status without entries is
     * missing
     */
    Map<SsfOutboxStatus, Long> countByStatus(String kind, String issuer);

}
