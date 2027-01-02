package org.easyssf.transmitter.outbox;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.auth.SsfTransmitterAuthorizer;
import org.easyssf.transmitter.auth.SsfTransmitterOperation;

/**
 * The outbox of one transmitter as whoever operates it sees it: how much waits, which
 * SETs were given up and why, and what to do about them. It looks at the entries of one
 * issuer in an outbox that several transmitters may share.
 *
 * <p>
 * An entry is a signed SET, which may hold personal data:
 * {@link SsfOutboxEntry#toString()} leaves the SET out, and so should whatever shows
 * entries to people.
 */
public final class SsfOutboxAdministration {

    private final SsfOutboxStore store;

    private final String issuer;

    private final Runnable requeued;

    private final SsfTransmitterAuthorizer authorizer;

    /**
     * @param store the outbox
     * @param issuer the issuer of the transmitter whose entries are looked at
     */
    public SsfOutboxAdministration(SsfOutboxStore store, String issuer) {
        this(store, issuer, () -> {
        });
    }

    /**
     * @param store the outbox
     * @param issuer the issuer of the transmitter whose entries are looked at
     * @param requeued is run when entries were queued anew, to have them delivered at
     * once and not when the outbox is next looked through
     */
    public SsfOutboxAdministration(SsfOutboxStore store, String issuer, Runnable requeued) {
        this(store, issuer, requeued, SsfTransmitterAuthorizer.ALLOW_ALL);
    }

    /**
     * @param store the outbox
     * @param issuer the issuer of the transmitter whose entries are looked at
     * @param requeued is run when entries were queued anew, to have them delivered at
     * once and not when the outbox is next looked through
     * @param authorizer says whether the caller may do an operation; it is asked with the
     * issuer, and with the receiver and the stream of the entry where one entry is asked
     * for
     */
    public SsfOutboxAdministration(SsfOutboxStore store, String issuer, Runnable requeued,
            SsfTransmitterAuthorizer authorizer) {
        SsfAssert.notNull(store, "store must not be null");
        SsfAssert.hasText(issuer, "issuer must not be empty");
        SsfAssert.notNull(requeued, "requeued must not be null");
        SsfAssert.notNull(authorizer, "authorizer must not be null");
        this.store = store;
        this.issuer = issuer;
        this.requeued = requeued;
        this.authorizer = authorizer;
    }

    private void check(SsfTransmitterOperation operation) {
        this.authorizer.check(operation, SsfTransmitterAuthorizer.Context.of(this.issuer));
    }

    /**
     * @param kind {@link SsfOutboxKinds#PUSH} or {@link SsfOutboxKinds#POLL}
     * @return how many entries the transmitter has in each status; a status without
     * entries is missing
     */
    public Map<SsfOutboxStatus, Long> counts(String kind) {
        check(SsfTransmitterOperation.OUTBOX_READ);
        return this.store.countByStatus(SsfOutboxKinds.of(kind), this.issuer);
    }

    /**
     * @param kind {@link SsfOutboxKinds#PUSH} or {@link SsfOutboxKinds#POLL}
     * @param limit how many entries to return at most
     * @return the SETs that were given up, oldest first, each with the error of its last
     * attempt
     */
    public List<SsfOutboxEntry> deadLetters(String kind, int limit) {
        return entries(kind, SsfOutboxStatus.DEAD_LETTER, limit);
    }

    /**
     * @param kind {@link SsfOutboxKinds#PUSH} or {@link SsfOutboxKinds#POLL}
     * @param status the status of the entries
     * @param limit how many entries to return at most
     * @return the entries of the transmitter in that status, oldest first
     */
    public List<SsfOutboxEntry> entries(String kind, SsfOutboxStatus status, int limit) {
        check(SsfTransmitterOperation.OUTBOX_READ);
        return this.store.findByStatus(SsfOutboxKinds.of(kind), this.issuer, status, limit);
    }

    /**
     * @param id the identifier of an entry
     * @return the entry, empty if the transmitter has none with that identifier
     */
    public Optional<SsfOutboxEntry> entry(String id) {
        Optional<SsfOutboxEntry> entry = own(id);
        // before the answer: whoever may not look does not learn whether it is there
        this.authorizer.check(SsfTransmitterOperation.OUTBOX_READ, new SsfTransmitterAuthorizer.Context(this.issuer,
                entry.map(SsfOutboxEntry::container).orElse(null), entry.map(SsfOutboxEntry::owner).orElse(null)));
        return entry;
    }

    private Optional<SsfOutboxEntry> own(String id) {
        return this.store.find(id).filter((entry) -> entry.issuer().equals(this.issuer));
    }

    /**
     * Queues entries anew that were given up or delivered: they are tried as if they had
     * just been queued, with all their attempts. What is pushed is pushed at once; what
     * is polled is there for the next poll request. Entries of other transmitters are
     * left alone.
     * @param kind {@link SsfOutboxKinds#PUSH} or {@link SsfOutboxKinds#POLL}
     * @param ids the identifiers of the entries
     * @return how many were queued anew
     */
    public int retry(String kind, Collection<String> ids) {
        check(SsfTransmitterOperation.OUTBOX_RETRY);
        int queued = this.store.requeue(SsfOutboxKinds.of(kind), own(ids));
        if (queued > 0) {
            this.requeued.run();
        }
        return queued;
    }

    /**
     * Removes entries for good. Entries of other transmitters are left alone.
     * @param kind {@link SsfOutboxKinds#PUSH} or {@link SsfOutboxKinds#POLL}
     * @param ids the identifiers of the entries
     * @return how many were removed
     */
    public int delete(String kind, Collection<String> ids) {
        check(SsfTransmitterOperation.OUTBOX_DELETE);
        return this.store.delete(SsfOutboxKinds.of(kind), own(ids));
    }

    private List<String> own(Collection<String> ids) {
        SsfAssert.notNull(ids, "ids must not be null");
        return ids.stream().filter((id) -> own(id).isPresent()).toList();
    }

}
