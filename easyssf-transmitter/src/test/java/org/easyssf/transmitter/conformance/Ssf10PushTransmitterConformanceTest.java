package org.easyssf.transmitter.conformance;

import org.easyssf.test.conformance.transmitter.TransmitterConformancePlan;

class Ssf10PushTransmitterConformanceTest extends EasyssfTransmitterConformanceTest {

    @Override
    protected TransmitterConformancePlan plan() {
        return TransmitterConformancePlan.SSF_1_0_PUSH;
    }

}
