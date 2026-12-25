package org.easyssf.conformance.transmitter;

import org.easyssf.test.conformance.transmitter.TransmitterConformancePlan;

class CaepInterop10PollSpringTransmitterConformanceTest extends SpringTransmitterConformanceTest {

    @Override
    protected TransmitterConformancePlan plan() {
        return TransmitterConformancePlan.CAEP_INTEROP_1_0_POLL;
    }

}
