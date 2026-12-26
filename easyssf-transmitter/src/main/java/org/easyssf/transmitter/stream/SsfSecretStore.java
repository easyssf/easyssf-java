package org.easyssf.transmitter.stream;

import org.easyssf.core.support.SsfAssert;

/**
 * Keeps the secrets a transmitter is handed away from where it keeps its streams. The one
 * secret there is so far is the {@code authorization_header} a receiver wants on the
 * pushes to its stream (RFC 8935, section 2): a credential the transmitter has to send
 * again and again, so it cannot keep a hash of it.
 *
 * <p>
 * A stream is stored with what {@link #store} returns in the place of the secret, a
 * reference: the path of the secret in a vault, for example. The secret itself is asked
 * for with {@link #resolve} right before a push, and for nothing else: a receiver that
 * reads its stream is not shown the header. {@link #plain()} is the default and keeps the
 * secret as its own reference, in clear text with the stream.
 *
 * <p>
 * An implementation is called while a stream is created, changed or deleted and on the
 * threads that push. What it throws from {@link #store} refuses the request of the
 * receiver, from {@link #resolve} has the push tried again later, and from
 * {@link #delete} is logged.
 */
public interface SsfSecretStore {

    /**
     * What a secret belongs to.
     *
     * @param issuer the issuer of the transmitter
     * @param receiver the name of the receiver of the stream
     * @param streamId the identifier of the stream
     */
    record Context(
            String issuer,
            String receiver,
            String streamId
    ) {

        public Context {
            SsfAssert.hasText(issuer, "issuer must not be empty");
            SsfAssert.hasText(receiver, "receiver must not be empty");
            SsfAssert.hasText(streamId, "streamId must not be empty");
        }

    }

    /**
     * Puts a secret away.
     * @param context the stream the secret is for
     * @param secret the secret
     * @return what is kept with the stream in its place; the same reference as before if
     * the secret of a stream is written to the same place again
     */
    String store(Context context, String secret);

    /**
     * @param context the stream the secret is for
     * @param reference what {@link #store} returned
     * @return the secret
     */
    String resolve(Context context, String reference);

    /**
     * The secret is not needed any more: its stream was deleted, or got another one under
     * another reference.
     * @param context the stream the secret was for
     * @param reference what {@link #store} returned
     */
    void delete(Context context, String reference);

    /**
     * @return a store that keeps nothing: a secret is its own reference and stays with
     * the stream, in clear text
     */
    static SsfSecretStore plain() {
        return new SsfSecretStore() {

            @Override
            public String store(Context context, String secret) {
                return secret;
            }

            @Override
            public String resolve(Context context, String reference) {
                return reference;
            }

            @Override
            public void delete(Context context, String reference) {
            }

        };
    }

}
