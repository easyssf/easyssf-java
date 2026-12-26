package org.easyssf.core.stream;

import java.util.LinkedHashMap;
import java.util.Map;

import org.easyssf.core.support.SsfTypeUtil;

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
     * The status a response of the status endpoint says (SSF 1.0, section 8.1.2.1). Each
     * member is read if it is a string and is {@code null} otherwise; nothing is checked,
     * a status that is none of the specification included, see {@link #state()}.
     * @param claims the members of the response, may be {@code null}
     * @return the status, {@code null} for no members
     */
    public static SsfStreamStatus from(Map<String, Object> claims) {
        if (claims == null) {
            return null;
        }
        return new SsfStreamStatus(SsfTypeUtil.string(claims, "stream_id"), SsfTypeUtil.string(claims, "status"),
                SsfTypeUtil.string(claims, "reason"));
    }

    /**
     * @return the status as the members of a response of the status endpoint, the mirror
     * of {@link #from(Map)}: {@code stream_id} and {@code status}, and {@code reason} if
     * there is one
     */
    public Map<String, Object> claims() {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("stream_id", this.streamId);
        claims.put("status", this.status);
        if (this.reason != null) {
            claims.put("reason", this.reason);
        }
        return claims;
    }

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
