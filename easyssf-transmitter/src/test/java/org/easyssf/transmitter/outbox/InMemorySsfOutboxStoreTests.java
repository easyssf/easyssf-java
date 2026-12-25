package org.easyssf.transmitter.outbox;

import org.easyssf.transmitter.contract.SsfOutboxStoreContract;
import org.easyssf.transmitter.contract.TestClock;

class InMemorySsfOutboxStoreTests extends SsfOutboxStoreContract {

    @Override
    protected SsfOutboxStore createStore(TestClock clock) {
        return new InMemorySsfOutboxStore(clock);
    }

}
