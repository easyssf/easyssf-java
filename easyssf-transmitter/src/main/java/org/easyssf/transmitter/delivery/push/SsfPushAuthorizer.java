package org.easyssf.transmitter.delivery.push;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;

import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.http.SsfHttpRequest;
import org.easyssf.core.http.SsfHttpResponse;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfCollections;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;

/**
 * Sends the request of a push in the way its receiver takes it for authorized. SSF knows
 * one way, the {@code Authorization} header the receiver names for its stream (SSF 1.0,
 * section 6.1.1), which {@link #header()} adds and which is the default. RFC 8935,
 * section 3 leaves the rest to the two sides: a receiver may want an access token the
 * transmitter gets for itself, a proof of possession with a nonce it hands out (DPoP, RFC
 * 9449), or a client certificate of its own.
 *
 * <p>
 * So an authorizer is handed the whole exchange: the request, as the pusher made it and
 * without any authorization, the stream it is for, and the client to send it with. It may
 * add headers, send with another client (one that presents a certificate for this
 * receiver), and send again when the first answer asks for something, such as a nonce.
 * What it returns is the answer the pusher judges the push by (RFC 8935, sections 2.2 to
 * 2.4).
 *
 * <p>
 * It is called on the thread that pushes, for every push of a stream by an
 * {@link SsfHttpSetPusher}.
 */
@FunctionalInterface
public interface SsfPushAuthorizer {

    /**
     * The stream a push is for, and what the transmitter adds to the request.
     */
    final class Context {

        private final String issuer;

        private final String receiver;

        private final String streamId;

        private final Optional<SsfReceiverRegistration> registration;

        private final String authorizationHeader;

        private final Map<String, String> traceHeaders;

        private Context(Builder builder) {
            this.issuer = builder.issuer;
            this.receiver = builder.receiver;
            this.streamId = builder.streamId;
            this.registration = builder.registration;
            this.authorizationHeader = builder.authorizationHeader;
            this.traceHeaders = builder.traceHeaders;
        }

        /**
         * @param issuer the issuer of the transmitter
         * @param receiver the name of the receiver of the stream
         * @param streamId the identifier of the stream
         */
        public static Builder builder(String issuer, String receiver, String streamId) {
            return new Builder(issuer, receiver, streamId);
        }

        public String issuer() {
            return this.issuer;
        }

        public String receiver() {
            return this.receiver;
        }

        public String streamId() {
            return this.streamId;
        }

        /**
         * @return what the transmitter knows of the receiver, empty for one that is not
         * registered
         */
        public Optional<SsfReceiverRegistration> registration() {
            return this.registration;
        }

        /**
         * @return the {@code Authorization} header the receiver named for the stream, as
         * the {@link org.easyssf.transmitter.stream.SsfSecretStore} of the transmitter
         * has it; {@code null} if it named none
         */
        public String authorizationHeader() {
            return this.authorizationHeader;
        }

        /**
         * @return the headers that carry the trace context of the transmitter to the
         * receiver ({@code traceparent}, {@code tracestate}); empty unless the
         * registration of the receiver says that its pushes carry it and the transmitter
         * is traced. An {@link SsfHttpSetPusher} has them on the request it hands over
         */
        public Map<String, String> traceHeaders() {
            return this.traceHeaders;
        }

        /**
         * Without the {@code Authorization} header, which is a secret.
         */
        @Override
        public String toString() {
            return "Context[issuer=" + this.issuer + ", receiver=" + this.receiver + ", streamId=" + this.streamId
                    + ", authorizationHeader=" + ((this.authorizationHeader != null) ? "(set)" : "(none)")
                    + ", traceHeaders=" + this.traceHeaders.keySet() + "]";
        }

        /**
         * Builds a {@link Context}.
         */
        public static final class Builder {

            private final String issuer;

            private final String receiver;

            private final String streamId;

            private Optional<SsfReceiverRegistration> registration = Optional.empty();

            private String authorizationHeader;

            private Map<String, String> traceHeaders = Map.of();

            private Builder(String issuer, String receiver, String streamId) {
                SsfAssert.hasText(issuer, "issuer must not be empty");
                SsfAssert.hasText(receiver, "receiver must not be empty");
                SsfAssert.hasText(streamId, "streamId must not be empty");
                this.issuer = issuer;
                this.receiver = receiver;
                this.streamId = streamId;
            }

            public Builder registration(Optional<SsfReceiverRegistration> registration) {
                this.registration = (registration != null) ? registration : Optional.empty();
                return this;
            }

            public Builder authorizationHeader(String authorizationHeader) {
                this.authorizationHeader = authorizationHeader;
                return this;
            }

            public Builder traceHeaders(Map<String, String> traceHeaders) {
                this.traceHeaders = SsfCollections.copyOf(traceHeaders);
                return this;
            }

            public Context build() {
                return new Context(this);
            }

        }

    }

    /**
     * Sends a push.
     * @param request the request to the push endpoint with the SET as its body, without
     * authorization, and with the {@link Context#traceHeaders() trace context} where the
     * receiver gets it
     * @param context the stream the push is for
     * @param client the client of the pusher
     * @return the answer of the receiver
     * @throws IOException if the receiver could not be reached, or what authorizes the
     * push could not be had: the push has failed and is tried again
     */
    SsfHttpResponse push(SsfHttpRequest request, Context context, SsfHttpClient client) throws IOException;

    /**
     * @return an authorizer that sends the {@code Authorization} header the receiver
     * named for its stream, and nothing if it named none
     */
    static SsfPushAuthorizer header() {
        return HEADER;
    }

    /**
     * The one {@link #header()} returns, so that a pusher can be asked whether it still
     * has the default.
     */
    SsfPushAuthorizer HEADER = (request, context, client) -> client.execute((context.authorizationHeader() != null)
            ? request.withHeader("Authorization", context.authorizationHeader()) : request);

}
