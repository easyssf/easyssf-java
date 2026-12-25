package org.easyssf.transmitter.metadata;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;

/**
 * The legacy metadata as the metadata of SSF 1.0 without what the drafts did not have:
 * the same endpoints, so a receiver of either profile calls the same transmitter. It
 * leaves out {@code spec_version}, {@code status_endpoint}, {@code authorization_schemes}
 * and {@code default_subjects}, and names the delivery methods as the drafts did.
 */
public class DefaultSseTransmitterMetadataProvider implements SseTransmitterMetadataProvider {

    private static final List<String> MEMBERS_OF_SSF_1_0 = List.of("spec_version", "status_endpoint",
            "authorization_schemes", "default_subjects");

    private final SsfTransmitterMetadataProvider metadataProvider;

    public DefaultSseTransmitterMetadataProvider() {
        this(new DefaultSsfTransmitterMetadataProvider());
    }

    /**
     * @param metadataProvider makes the metadata of SSF 1.0, which says where the
     * endpoints are
     */
    public DefaultSseTransmitterMetadataProvider(SsfTransmitterMetadataProvider metadataProvider) {
        SsfAssert.notNull(metadataProvider, "metadataProvider must not be null");
        this.metadataProvider = metadataProvider;
    }

    @Override
    public Map<String, Object> getMetadata(SsfTransmitterSettings settings) {
        Map<String, Object> claims = new LinkedHashMap<>(this.metadataProvider.getMetadata(settings).claims());
        MEMBERS_OF_SSF_1_0.forEach(claims::remove);
        claims.put("delivery_methods_supported",
                settings.deliveryMethods().stream().map(SsfDeliveryMethod::legacyUri).toList());
        return claims;
    }

}
