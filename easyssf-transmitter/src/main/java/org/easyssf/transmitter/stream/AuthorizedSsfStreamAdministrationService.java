package org.easyssf.transmitter.stream;

import java.util.List;
import java.util.Optional;

import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.transmitter.auth.SsfTransmitterAuthorizer;
import org.easyssf.transmitter.auth.SsfTransmitterOperation;

/**
 * Asks an {@link SsfTransmitterAuthorizer} before each operation, with the receiver of
 * the stream where the operation is about one.
 */
final class AuthorizedSsfStreamAdministrationService implements SsfStreamAdministrationService {

    private final SsfStreamAdministrationService delegate;

    private final String issuer;

    private final SsfTransmitterAuthorizer authorizer;

    AuthorizedSsfStreamAdministrationService(SsfStreamAdministrationService delegate, String issuer,
            SsfTransmitterAuthorizer authorizer) {
        this.delegate = delegate;
        this.issuer = issuer;
        this.authorizer = authorizer;
    }

    @Override
    public List<SsfEventStream> getEventStreams() {
        this.authorizer.check(SsfTransmitterOperation.STREAM_READ, SsfTransmitterAuthorizer.Context.of(this.issuer));
        return this.delegate.getEventStreams();
    }

    @Override
    public Optional<SsfEventStream> findEventStream(String streamId) {
        Optional<SsfEventStream> stream = this.delegate.findEventStream(streamId);
        // before the answer: whoever may not look does not learn whether it is there
        this.authorizer.check(SsfTransmitterOperation.STREAM_READ, context(stream, streamId));
        return stream;
    }

    @Override
    public SsfStreamStatus updateStatus(String streamId, String status, String reason) {
        check(SsfTransmitterOperation.STREAM_STATUS, streamId);
        return this.delegate.updateStatus(streamId, status, reason);
    }

    @Override
    public void deleteStream(String streamId) {
        check(SsfTransmitterOperation.STREAM_DELETE, streamId);
        this.delegate.deleteStream(streamId);
    }

    @Override
    public List<SsfEventStream> expireInactiveStreams() {
        this.authorizer.check(SsfTransmitterOperation.STREAM_EXPIRE, SsfTransmitterAuthorizer.Context.of(this.issuer));
        return this.delegate.expireInactiveStreams();
    }

    @Override
    public void sendVerification(String streamId) {
        check(SsfTransmitterOperation.STREAM_VERIFY, streamId);
        this.delegate.sendVerification(streamId);
    }

    private void check(SsfTransmitterOperation operation, String streamId) {
        this.authorizer.check(operation, context(this.delegate.findEventStream(streamId), streamId));
    }

    private SsfTransmitterAuthorizer.Context context(Optional<SsfEventStream> stream, String streamId) {
        return new SsfTransmitterAuthorizer.Context(this.issuer, stream.map(SsfEventStream::receiver).orElse(null),
                streamId);
    }

}
