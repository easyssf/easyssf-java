package org.easyssf.transmitter;

import java.net.URI;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.easyssf.transmitter.delivery.push.SsfSetPusher;

/**
 * A pusher that sends nothing and remembers what it was asked to send.
 */
final class RecordingSetPusher implements SsfSetPusher {

    record Push(
            URI endpoint,
            String authorizationHeader,
            String encodedSet
    ) {
    }

    final List<Push> pushes = new CopyOnWriteArrayList<>();

    volatile Result result = Result.accepted(202);

    @Override
    public Result push(URI endpoint, String authorizationHeader, String encodedSet) {
        this.pushes.add(new Push(endpoint, authorizationHeader, encodedSet));
        return this.result;
    }

}
