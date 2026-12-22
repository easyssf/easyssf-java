package org.easyssf.transmitter.conformance;

import org.easyssf.test.conformance.transmitter.TransmitterConformancePlan;

class CaepInterop10PollTransmitterConformanceTest extends EasyssfTransmitterConformanceTest {

    @Override
    protected TransmitterConformancePlan plan() {
        return TransmitterConformancePlan.CAEP_INTEROP_1_0_POLL;
    }

}
