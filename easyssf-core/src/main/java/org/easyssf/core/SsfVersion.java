package org.easyssf.core;

/**
 * A version of the Shared Signals Framework specification, as a transmitter names the one
 * it implements in the {@code spec_version} of its metadata (SSF 1.0, section 7.1): the
 * numerical portion of the name of the specification, {@code 1_0} for the final one and
 * {@code 1_0-ID1} for an implementer's draft.
 *
 * <p>
 * These are the versions easyssf knows, in the order they were published. A transmitter
 * may name another one, so what is read from metadata stays a string
 * ({@code SsfTransmitterMetadata.specVersion()}), and {@link #from(String)} tells whether
 * it is one of these. The version says what a transmitter claims; how a receiver and a
 * transmitter talk to each other is the {@link SsfProfile}.
 */
public enum SsfVersion {

    /**
     * The first implementer's draft, published as the Shared Signals and Events Framework
     * (SSE), <a href=
     * "https://openid.net/specs/openid-sse-framework-1_0-ID1.html">openid-sse-framework-1_0-ID1</a>.
     * A transmitter that names no version is taken to implement this one (SSF 1.0,
     * section 7.1).
     */
    SSF_1_0_ID1("1_0-ID1"),

    /**
     * The second implementer's draft, <a href=
     * "https://openid.net/specs/openid-sharedsignals-framework-1_0-ID2.html">openid-sharedsignals-framework-1_0-ID2</a>.
     */
    SSF_1_0_ID2("1_0-ID2"),

    /**
     * The third implementer's draft, <a href=
     * "https://openid.net/specs/openid-sharedsignals-framework-1_0-ID3.html">openid-sharedsignals-framework-1_0-ID3</a>.
     */
    SSF_1_0_ID3("1_0-ID3"),

    /**
     * The final OpenID Shared Signals Framework 1.0, <a href=
     * "https://openid.net/specs/openid-sharedsignals-framework-1_0-final.html">openid-sharedsignals-framework-1_0</a>.
     */
    SSF_1_0("1_0");

    private final String value;

    SsfVersion(String value) {
        this.value = value;
    }

    /**
     * @return the version as it stands in {@code spec_version}, {@code 1_0} for instance
     */
    public String value() {
        return this.value;
    }

    /**
     * @return whether this is an implementer's draft and no final specification
     */
    public boolean isDraft() {
        return this.value.contains("-ID");
    }

    /**
     * @param specVersion the {@code spec_version} of a transmitter, {@code null} if it
     * names none
     * @return the version of that name; {@link #SSF_1_0_ID1} for a transmitter that names
     * none, which is what it is taken to implement then (SSF 1.0, section 7.1);
     * {@code null} for a version easyssf does not know
     */
    public static SsfVersion from(String specVersion) {
        if (specVersion == null) {
            return SSF_1_0_ID1;
        }
        for (SsfVersion version : values()) {
            if (version.value.equals(specVersion)) {
                return version;
            }
        }
        return null;
    }

    @Override
    public String toString() {
        return this.value;
    }

}
