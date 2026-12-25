package org.easyssf.transmitter.outbox;

import org.easyssf.core.support.SsfAssert;

/**
 * The second half of delivering an entry, made by
 * {@link SsfOutboxDeliveryHandler#prepare(SsfOutboxEntry)}: the call to the destination.
 * It runs while nothing of the outbox is locked and may take as long as a destination
 * takes to answer, so everything it needs was looked up when it was made.
 */
@FunctionalInterface
public interface SsfOutboxDelivery {

    /**
     * Delivers. An exception counts as {@link SsfOutboxResult#retry(String)}.
     */
    SsfOutboxResult execute();

    /**
     * @return a delivery whose result is known without calling anybody: the destination
     * is gone or paused
     */
    static SsfOutboxDelivery settled(SsfOutboxResult result) {
        SsfAssert.notNull(result, "result must not be null");
        return () -> result;
    }

}
