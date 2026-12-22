package org.easyssf.test.conformance.transmitter;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import org.easyssf.core.SsfDeliveryMethod;

/**
 * The transmitter test plans of the OpenID conformance suite, with the variant the tests
 * create them with. All of them use a fixed access token ({@code ssf_auth_mode=static})
 * and find the transmitter metadata from the issuer
 * ({@code ssf_server_metadata=discovery}).
 */
public enum TransmitterConformancePlan {

    SSF_1_0_POLL("openid-ssf-transmitter-test-plan", SsfDeliveryMethod.POLL, "default"),

    SSF_1_0_PUSH("openid-ssf-transmitter-test-plan", SsfDeliveryMethod.PUSH, "default"),

    /** the plan fixes the profile itself */
    CAEP_INTEROP_1_0_POLL("openid-ssf-transmitter-caep-test-plan", SsfDeliveryMethod.POLL, null),

    CAEP_INTEROP_1_0_PUSH("openid-ssf-transmitter-caep-test-plan", SsfDeliveryMethod.PUSH, null);

    private final String planName;

    private final SsfDeliveryMethod deliveryMethod;

    private final Map<String, String> variant;

    TransmitterConformancePlan(String planName, SsfDeliveryMethod deliveryMethod, String profile) {
        this.planName = planName;
        this.deliveryMethod = deliveryMethod;
        Map<String, String> variant = new LinkedHashMap<>();
        variant.put("ssf_delivery_mode", deliveryMethod.name().toLowerCase(Locale.ROOT));
        variant.put("ssf_auth_mode", "static");
        variant.put("ssf_server_metadata", "discovery");
        if (profile != null) {
            variant.put("ssf_profile", profile);
        }
        this.variant = Map.copyOf(variant);
    }

    public String planName() {
        return this.planName;
    }

    public SsfDeliveryMethod deliveryMethod() {
        return this.deliveryMethod;
    }

    public Map<String, String> variant() {
        return this.variant;
    }

    public boolean isCaepInterop() {
        return !this.variant.containsKey("ssf_profile");
    }

}
