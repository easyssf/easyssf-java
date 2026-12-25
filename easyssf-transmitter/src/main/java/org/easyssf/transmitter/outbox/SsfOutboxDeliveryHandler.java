package org.easyssf.transmitter.outbox;

/**
 * Knows how the entries of one kind reach their destination. The {@link SsfOutboxDrainer
 * drainer} knows nothing about destinations: for every entry it claimed it asks the
 * handler to {@linkplain #prepare(SsfOutboxEntry) prepare} the delivery, runs it, and
 * records what the result says.
 *
 * <p>
 * Delivering has two halves so that looking things up and calling the destination can be
 * told apart: {@code prepare} reads what the delivery needs, the stream of a SET with its
 * endpoint and credentials, and may find that there is nothing to deliver to;
 * {@link SsfOutboxDelivery#execute()} makes the call and reads nothing any more.
 *
 * <p>
 * A delivery has to end well within the time a tick may hold an entry
 * ({@link SsfOutboxSettings#claimLease()}), by timeouts of its own: one that takes longer
 * may be repeated by another tick.
 */
public interface SsfOutboxDeliveryHandler {

    /**
     * @return the kind of the entries this handler delivers
     */
    String kind();

    /**
     * Prepares the delivery of an entry. An exception, and {@code null}, count as
     * {@link SsfOutboxResult#retry(String)}.
     * @param entry the entry, held by the tick that asks
     * @return the delivery, or one that is
     * {@linkplain SsfOutboxDelivery#settled(SsfOutboxResult) settled}
     */
    SsfOutboxDelivery prepare(SsfOutboxEntry entry);

}
