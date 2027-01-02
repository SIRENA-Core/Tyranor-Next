package com.core.mkxp;

/** Pure Java lifecycle policy decisions shared by MkxpActivity and JVM tests. */
public final class MkxpHostPolicy {
    private MkxpHostPolicy() {}

    public enum Termination { NONE, NORMAL, STARTUP_FAILED }

    /** Terminal session states whose late native reject must not overwrite diagnostics. */
    public static boolean isTerminalGateState(MkxpSessionGate.State state) {
        return state == MkxpSessionGate.State.FAILED
                || state == MkxpSessionGate.State.EXITED
                || state == MkxpSessionGate.State.EXITING
                || state == MkxpSessionGate.State.DESTROYED;
    }

    /**
     * A nativeAttachSurface/nativeStart rejection is ignored when the gate is
     * already terminal or a native terminal callback is queued for delivery.
     */
    public static boolean shouldIgnoreNativeReject(MkxpSessionGate.State state,
                                                   boolean callbackPending) {
        return isTerminalGateState(state) || callbackPending;
    }

    /** Host native state must be skipped once the Activity is finishing/destroyed. */
    public static boolean shouldSkipHostSurfaceLifecycle(boolean finishing,
                                                         boolean activityDestroyed,
                                                         boolean hostDestroyed) {
        return finishing || activityDestroyed || hostDestroyed;
    }

    /** Keep the failure panel visible until the user leaves, when one was attached. */
    public static boolean shouldKeepFailurePanel(boolean startupFailed, boolean hasOverlay,
                                                 boolean userRequestedExit,
                                                 boolean finishing) {
        return startupFailed && hasOverlay && !userRequestedExit && !finishing;
    }

    /**
     * A finish() call from the SDLMain thread is posted to the main looper so
     * native error/exit callbacks queued before SDL_main returned are delivered
     * first; otherwise the Activity could close before the startup failure
     * panel is shown.
     */
    public static boolean shouldDeferFinishToMainThread(boolean onMainThread, boolean destroyed) {
        return !onMainThread && !destroyed;
    }

    /**
     * Canonical path comparison for singleInstance onNewIntent admission.
     * Falls back to raw string equality when the path cannot be canonicalized.
     */
    public static boolean sameGamePath(String first, String second) {
        if (first == null || second == null) return first == null && second == null;
        try {
            return new java.io.File(first).getCanonicalPath()
                    .equals(new java.io.File(second).getCanonicalPath());
        } catch (java.io.IOException | RuntimeException failure) {
            return first.equals(second);
        }
    }

    /** Termination classification used by onDestroy() diagnostics. */
    public static Termination terminationFor(boolean startupFailed, boolean normalExit,
                                             boolean userRequestedExit) {
        if (startupFailed) return Termination.STARTUP_FAILED;
        if (normalExit || userRequestedExit) return Termination.NORMAL;
        return Termination.NONE;
    }
}
