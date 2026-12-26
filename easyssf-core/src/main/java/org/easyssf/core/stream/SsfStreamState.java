package org.easyssf.core.stream;

import java.util.List;

/**
 * The values the status of an event stream has in SSF 1.0, section 8.1.2. The
 * {@link SsfStreamStatus#status() status} itself is text, as a receiver reads it from its
 * transmitter and has to be able to tell what it read; this is that text as one of the
 * values the specification defines.
 */
public enum SsfStreamState {

    /**
     * The transmitter transmits events over the stream.
     */
    ENABLED(SsfStreamStatus.ENABLED),

    /**
     * The transmitter transmits no events over the stream and holds them for when it is
     * enabled again.
     */
    PAUSED(SsfStreamStatus.PAUSED),

    /**
     * The transmitter transmits no events over the stream and holds none.
     */
    DISABLED(SsfStreamStatus.DISABLED);

    private final String value;

    SsfStreamState(String value) {
        this.value = value;
    }

    /**
     * The value as a stream status carries it: {@code enabled}, {@code paused} or
     * {@code disabled}.
     */
    public String value() {
        return this.value;
    }

    /**
     * @param status the {@code status} of a stream
     * @return the state of that name, {@code null} if it is none of SSF 1.0, which
     * includes {@code null}. The names are case-sensitive, as the specification writes
     * them
     */
    public static SsfStreamState from(String status) {
        for (SsfStreamState state : values()) {
            if (state.value.equals(status)) {
                return state;
            }
        }
        return null;
    }

    /**
     * @return the values of all states, in the order of the specification
     */
    public static List<String> names() {
        return List.of(ENABLED.value, PAUSED.value, DISABLED.value);
    }

}
