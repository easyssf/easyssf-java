package org.easyssf.transmitter.stream;

import java.util.Objects;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamDelivery;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.core.support.SsfAssert;

/**
 * An event stream as a transmitter keeps it: its configuration, what the receiver asked
 * for, its status, and the {@link SsfStreamMetadata metadata} only the transmitter and
 * the application see. The subjects of a stream, of which there may be thousands, are not
 * part of it: they are in the {@link SsfStreamSubjectStore}. Immutable; a change is a new
 * stream built {@link #toBuilder() from this one}.
 */
public final class SsfEventStream {

    private final String receiver;

    private final SsfStreamConfiguration configuration;

    private final SsfStreamRequest request;

    private final SsfStreamStatus status;

    private final SsfStreamMetadata metadata;

    private SsfEventStream(Builder builder) {
        SsfAssert.hasText(builder.receiver, "receiver must not be empty");
        SsfAssert.notNull(builder.configuration, "configuration must not be null");
        SsfAssert.hasText(builder.configuration.streamId(), "configuration must have a stream_id");
        SsfAssert.hasText(builder.configuration.issuer(), "configuration must have an issuer");
        SsfAssert.notNull(builder.request, "request must not be null");
        SsfAssert.notNull(builder.metadata, "metadata must not be null");
        this.receiver = builder.receiver;
        this.configuration = builder.configuration;
        this.request = builder.request;
        // SSF 1.0, section 8.1.2: a stream is enabled unless something else is said
        this.status = (builder.status != null) ? builder.status
                : new SsfStreamStatus(builder.configuration.streamId(), SsfStreamStatus.ENABLED, null);
        this.metadata = builder.metadata;
    }

    /**
     * Starts a stream of a receiver.
     * @param receiver the receiver the stream belongs to; its name is unique for the
     * transmitter only
     */
    public static Builder builder(String receiver) {
        return new Builder(receiver);
    }

    /**
     * @return a builder with everything of this stream, to change some of it
     */
    public Builder toBuilder() {
        return new Builder(this.receiver).configuration(this.configuration)
            .request(this.request)
            .status(this.status)
            .metadata(this.metadata);
    }

    /**
     * The receiver the stream belongs to.
     */
    public String receiver() {
        return this.receiver;
    }

    /**
     * The configuration as the receiver reads it (SSF 1.0, section 8.1.1).
     */
    public SsfStreamConfiguration configuration() {
        return this.configuration;
    }

    /**
     * What the receiver supplied for the stream, with the {@code Authorization} header it
     * asked for on pushes (SSF 1.0, section 6.1.1), which the configuration leaves out.
     */
    public SsfStreamRequest request() {
        return this.request;
    }

    /**
     * The status of the stream (SSF 1.0, section 8.1.2).
     */
    public SsfStreamStatus status() {
        return this.status;
    }

    /**
     * What the transmitter and the application note at the stream for themselves; not
     * part of what the receiver reads.
     */
    public SsfStreamMetadata metadata() {
        return this.metadata;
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

    /**
     * Whether the stream is pushed to, by either name of the method: {@code
     * urn:ietf:rfc:8935} of SSF 1.0 or the one of the drafts before it (see
     * {@link SsfDeliveryMethod#legacyUri()}), which a receiver of the SSE profile asks
     * for.
     */
    public boolean isPush() {
        return SsfDeliveryMethod.fromUri(this.configuration.deliveryMethod()) == SsfDeliveryMethod.PUSH;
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

    @Override
    public boolean equals(Object other) {
        return other instanceof SsfEventStream stream && this.receiver.equals(stream.receiver)
                && this.configuration.equals(stream.configuration) && this.request.equals(stream.request)
                && this.status.equals(stream.status) && this.metadata.equals(stream.metadata);
    }

    @Override
    public int hashCode() {
        return Objects.hash(this.receiver, this.configuration, this.request, this.status, this.metadata);
    }

    /**
     * Without the {@code Authorization} header of a push delivery, which is a secret.
     */
    @Override
    public String toString() {
        return "SsfEventStream[receiver=" + this.receiver + ", configuration=" + this.configuration + ", status="
                + this.status.status() + ", metadata=" + this.metadata + "]";
    }

    /**
     * Builds an {@link SsfEventStream}.
     */
    public static final class Builder {

        private final String receiver;

        private SsfStreamConfiguration configuration;

        private SsfStreamRequest request;

        private SsfStreamStatus status;

        private SsfStreamMetadata metadata;

        private Builder(String receiver) {
            this.receiver = receiver;
        }

        /**
         * @param configuration the configuration as the receiver reads it, with its
         * {@code stream_id} and {@code iss}
         */
        public Builder configuration(SsfStreamConfiguration configuration) {
            this.configuration = configuration;
            return this;
        }

        /**
         * @param request what the receiver supplied, with the {@code Authorization}
         * header for pushes
         */
        public Builder request(SsfStreamRequest request) {
            this.request = request;
            return this;
        }

        /**
         * @param status the status of the stream; enabled if none is set
         */
        public Builder status(SsfStreamStatus status) {
            this.status = status;
            return this;
        }

        /**
         * @param status {@code enabled}, {@code paused} or {@code disabled}
         * @param reason why, may be {@code null}
         */
        public Builder status(String status, String reason) {
            SsfAssert.notNull(this.configuration, "set the configuration before the status");
            return status(new SsfStreamStatus(this.configuration.streamId(), status, reason));
        }

        /**
         * @param metadata what the transmitter and the application note at the stream:
         * when it was created and changed, and attributes of the application
         */
        public Builder metadata(SsfStreamMetadata metadata) {
            this.metadata = metadata;
            return this;
        }

        public SsfEventStream build() {
            return new SsfEventStream(this);
        }

    }

}
