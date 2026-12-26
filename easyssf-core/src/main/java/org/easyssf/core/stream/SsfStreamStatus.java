package org.easyssf.core.stream;

/**
 * The status of an event stream (SSF 1.0, section 8.1.2).
 *
 * @param streamId the identifier of the stream
 * @param status {@code enabled}, {@code paused} or {@code disabled}; text, so that a
 * receiver can tell what its transmitter said also when it is none of the three. See
 * {@link #state()}
 * @param reason why the stream has that status, may be {@code null}
 */
public record SsfStreamStatus(
        String streamId,
        String status,
        String reason
) {

    public static final String ENABLED = "enabled";

    public static final String PAUSED = "paused";

    public static final String DISABLED = "disabled";

    /**
     * @return the status as one of the values of SSF 1.0, {@code null} if it is none of
     * them
     */
    public SsfStreamState state() {
        return SsfStreamState.from(this.status);
    }

    public boolean isEnabled() {
        return state() == SsfStreamState.ENABLED;
    }

    public boolean isPaused() {
        return state() == SsfStreamState.PAUSED;
    }

    public boolean isDisabled() {
        return state() == SsfStreamState.DISABLED;
    }

}
