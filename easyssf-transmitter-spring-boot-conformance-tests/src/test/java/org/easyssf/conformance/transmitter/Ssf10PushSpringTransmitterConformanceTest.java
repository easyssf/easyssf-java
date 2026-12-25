package org.easyssf.conformance.transmitter;

import org.easyssf.test.conformance.transmitter.TransmitterConformancePlan;

class Ssf10PushSpringTransmitterConformanceTest extends SpringTransmitterConformanceTest {

    @Override
    protected TransmitterConformancePlan plan() {
        return TransmitterConformancePlan.SSF_1_0_PUSH;
    }

}
