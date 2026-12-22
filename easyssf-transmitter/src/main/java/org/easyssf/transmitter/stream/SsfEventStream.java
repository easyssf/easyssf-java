package org.easyssf.transmitter.stream;

import java.util.List;
import java.util.Map;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamDelivery;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfCollections;

/**
 * An event stream as the transmitter keeps it.
 *
 * @param receiver the receiver the stream belongs to
 * @param configuration the configuration as the receiver reads it (SSF 1.0, section
 * 8.1.1)
 * @param request what the receiver supplied for the stream, with the
 * {@code Authorization} header it asked for on pushes (SSF 1.0, section 6.1.1), which the
 * configuration leaves out
 * @param status the status of the stream (SSF 1.0, section 8.1.2)
 * @param subjects the subjects the receiver added to the stream (SSF 1.0, section 8.1.3)
 */
public record SsfEventStream(String receiver, SsfStreamConfiguration configuration, SsfStreamRequest request,
        SsfStreamStatus status, List<Map<String, Object>> subjects) {

    public SsfEventStream {
        SsfAssert.hasText(receiver, "receiver must not be empty");
        SsfAssert.notNull(configuration, "configuration must not be null");
        SsfAssert.hasText(configuration.streamId(), "configuration must have a stream_id");
        SsfAssert.hasText(configuration.issuer(), "configuration must have an issuer");
        SsfAssert.notNull(request, "request must not be null");
        SsfAssert.notNull(status, "status must not be null");
        subjects = SsfCollections.copyOf(subjects);
    }

    /**
     * The issuer of the transmitter the stream belongs to.
     */
    public String issuer() {
        return this.configuration.issuer();
    }

    public String streamId() {
        return this.configuration.streamId();
    }

    public boolean isPush() {
        return SsfDeliveryMethod.PUSH.uri().equals(this.configuration.deliveryMethod());
    }

    public boolean isEnabled() {
        return SsfStreamStatus.ENABLED.equals(this.status.status());
    }

    public boolean isDisabled() {
        return SsfStreamStatus.DISABLED.equals(this.status.status());
    }

    /**
     * The {@code Authorization} header to send with a push, {@code null} for none.
     */
    public String pushAuthorizationHeader() {
        return this.request.delivery().map(SsfStreamDelivery::authorizationHeader).orElse(null);
    }

    public SsfEventStream withRequest(SsfStreamConfiguration configuration, SsfStreamRequest request) {
        return new SsfEventStream(this.receiver, configuration, request, this.status, this.subjects);
    }

    public SsfEventStream withStatus(String status, String reason) {
        return new SsfEventStream(this.receiver, this.configuration, this.request,
                new SsfStreamStatus(streamId(), status, reason), this.subjects);
    }

    public SsfEventStream withSubjects(List<Map<String, Object>> subjects) {
        return new SsfEventStream(this.receiver, this.configuration, this.request, this.status, subjects);
    }

}
