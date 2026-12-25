package org.easyssf.conformance.transmitter;

import org.easyssf.test.conformance.transmitter.TransmitterConformancePlan;

class CaepInterop10PushSpringTransmitterConformanceTest extends SpringTransmitterConformanceTest {

    @Override
    protected TransmitterConformancePlan plan() {
        return TransmitterConformancePlan.CAEP_INTEROP_1_0_PUSH;
    }

}
