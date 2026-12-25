package org.easyssf.core;

/**
 * The version of the protocol a receiver and a transmitter speak with each other: what
 * the transmitter metadata, a stream configuration and a SET look like.
 */
public enum SsfProfile {

    /**
     * OpenID Shared Signals Framework 1.0, <a href=
     * "https://openid.net/specs/openid-sharedsignals-framework-1_0-final.html">openid-sharedsignals-framework-1_0</a>.
     */
    SSF_1_0,

    /**
     * The legacy profile of the drafts that were published as the Shared Signals and
     * Events Framework (SSE), <a href=
     * "https://openid.net/specs/openid-sse-framework-1_0.html">openid-sse-framework-1_0</a>,
     * with CAEP events. Receivers that were built against it and never moved on need it:
     * Apple Business Manager and Apple School Manager do.
     *
     * <p>
     * What differs from SSF 1.0: the transmitter metadata is at
     * {@code /.well-known/sse-configuration} and has neither {@code spec_version},
     * {@code status_endpoint}, {@code authorization_schemes} nor
     * {@code default_subjects}; the delivery methods are named by
     * {@link SsfDeliveryMethod#legacyUri()}; and a SET has no {@code sub_id} and no
     * {@code txn}, but a {@code subject} in each of its events.
     */
    SSE_CAEP

}
