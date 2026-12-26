package org.easyssf.transmitter.outbox;

import org.easyssf.core.support.SsfAssert;

/**
 * Whose entries of the outbox are meant: the destination entries of a kind go to. For the
 * SETs of a transmitter that is a stream of an issuer, not its receiver: a receiver may
 * have several streams, each delivered in its own way. The entries of one owner are
 * delivered in the order they were queued and by one drainer at a time.
 *
 * @param kind the kind of the entries, see {@link SsfOutboxKinds}
 * @param issuer the issuer of the transmitter the entries belong to; an outbox may be
 * shared by several transmitters
 * @param name the name of the owner: the identifier of the stream
 */
public record SsfOutboxOwner(
        String kind,
        String issuer,
        String name
) {

    public SsfOutboxOwner {
        SsfAssert.hasText(kind, "kind must not be empty");
        SsfAssert.hasText(issuer, "issuer must not be empty");
        SsfAssert.hasText(name, "name must not be empty");
    }

    /**
     * @return the same owner for entries of another kind
     */
    public SsfOutboxOwner withKind(String kind) {
        return new SsfOutboxOwner(kind, this.issuer, this.name);
    }

}
