package org.easyssf.transmitter.conformance;

import org.easyssf.test.conformance.transmitter.TransmitterConformancePlan;

class Ssf10PollTransmitterConformanceTest extends EasyssfTransmitterConformanceTest {

    @Override
    protected TransmitterConformancePlan plan() {
        return TransmitterConformancePlan.SSF_1_0_POLL;
    }

}
