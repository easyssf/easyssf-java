package org.easyssf.transmitter.auth;

/**
 * Whether the current thread runs something of the application itself, see
 * {@link SsfTransmitterAuthorizer#asSystem(java.util.function.Supplier)}.
 */
final class SsfSystemCaller {

    private static final ThreadLocal<Integer> DEPTH = new ThreadLocal<>();

    private SsfSystemCaller() {
    }

    static boolean isActive() {
        return DEPTH.get() != null;
    }

    static void enter() {
        Integer depth = DEPTH.get();
        DEPTH.set((depth != null) ? depth + 1 : 1);
    }

    static void leave() {
        Integer depth = DEPTH.get();
        if (depth == null || depth <= 1) {
            DEPTH.remove();
        }
        else {
            DEPTH.set(depth - 1);
        }
    }

}
