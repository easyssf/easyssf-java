package org.easyssf.conformance.transmitter;

import org.easyssf.test.conformance.transmitter.TransmitterConformancePlan;

class Ssf10PollSpringTransmitterConformanceTest extends SpringTransmitterConformanceTest {

    @Override
    protected TransmitterConformancePlan plan() {
        return TransmitterConformancePlan.SSF_1_0_POLL;
    }

}
