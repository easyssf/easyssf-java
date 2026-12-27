package org.easyssf.transmitter.auth;

import java.util.function.Supplier;

import org.easyssf.core.support.SsfAssert;

/**
 * Says whether whoever calls may do an operation on a transmitter: asked by what the
 * application operates a transmitter with, {@code SsfStreamAdministrationService} and
 * {@code SsfOutboxAdministration}, before anything is done or returned. Not asked for
 * what a receiver does with its own stream, which its {@link SsfReceiverAuthenticator}
 * decides, nor for what a transmitter does by itself.
 *
 * <p>
 * The caller is not handed over, as a security framework knows who calls: an
 * implementation reads it from where its framework keeps it, the security context of
 * Spring Security or the security identity of Quarkus, and maps the operation to what the
 * framework checks, an authority or a permission ({@link SsfTransmitterOperation#value()
 * stream:delete}).
 *
 * <p>
 * By default everything is allowed: an application that calls the administration from its
 * own code only needs no check.
 */
@FunctionalInterface
public interface SsfTransmitterAuthorizer {

    /**
     * Allows everything.
     */
    SsfTransmitterAuthorizer ALLOW_ALL = (operation, context) -> {
    };

    /**
     * Returns if the caller may do the operation.
     * @param operation what is to be done
     * @param context what it is done to
     * @throws SsfAccessDeniedException if the caller may not. An implementation for a
     * framework may throw what its framework throws instead, so that a request is
     * answered as for every other check of the application: with 401 for a caller that is
     * not known and 403 for one that is not allowed
     */
    void authorize(SsfTransmitterOperation operation, Context context);

    /**
     * What the library calls: {@link #authorize} unless the thread runs
     * {@link #asSystem(Supplier) as the application itself}.
     */
    default void check(SsfTransmitterOperation operation, Context context) {
        SsfAssert.notNull(operation, "operation must not be null");
        SsfAssert.notNull(context, "context must not be null");
        if (!SsfSystemCaller.isActive()) {
            authorize(operation, context);
        }
    }

    /**
     * Runs something as the application itself and not for a caller: a job that tidies
     * up, a listener of the application. No authorizer is asked for what the action does
     * on this thread; what it hands to another thread is checked there.
     * @param action what to run
     * @return what the action returned
     */
    static <T> T asSystem(Supplier<T> action) {
        SsfAssert.notNull(action, "action must not be null");
        SsfSystemCaller.enter();
        try {
            return action.get();
        }
        finally {
            SsfSystemCaller.leave();
        }
    }

    /**
     * Runs something as the application itself, see {@link #asSystem(Supplier)}.
     */
    static void asSystem(Runnable action) {
        SsfAssert.notNull(action, "action must not be null");
        asSystem(() -> {
            action.run();
            return null;
        });
    }

    /**
     * What an operation is done to. A member is {@code null} where the operation is about
     * more than one of its kind: looking at all streams of a transmitter names no
     * receiver and no stream.
     *
     * @param issuer the issuer of the transmitter, which is the tenant where an
     * application has several; {@code null} for an operation on all transmitters of the
     * application
     * @param receiver the name of the receiver the stream or the entry belongs to
     * @param streamId the identifier of the stream
     */
    record Context(
            String issuer,
            String receiver,
            String streamId
    ) {

        /**
         * @param issuer the issuer of the transmitter
         * @return the context of an operation on the transmitter as a whole
         */
        public static Context of(String issuer) {
            return new Context(issuer, null, null);
        }

    }

}
