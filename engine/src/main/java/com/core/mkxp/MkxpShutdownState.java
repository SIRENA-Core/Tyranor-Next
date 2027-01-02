package com.core.mkxp;

/**
 * Captures native callbacks observed while MkxpActivity is waiting in
 * nativeDestroy(). The main thread is blocked during that join, so callbacks
 * posted to the main looper cannot run; recording the callback here guarantees
 * an ENGINE_STUCK / EXIT_STUCK diagnostic can still be recorded before the
 * process is terminated.
 */
public final class MkxpShutdownState {
    /**
     * Native JNI nativeDestroy() waits 5 s; the C++ entry waits about 3 s for
     * the RGSS thread acknowledgement before emitting ENGINE_STUCK/EXIT_STUCK,
     * leaving time for the STUCK callback to reach Java before the timeout.
     */
    public static final long NATIVE_DESTROY_TIMEOUT_MS = 5000L;
    public static final long ENTRY_ACK_WAIT_MS = 3000L;

    private volatile int errorCode = MkxpErrorCode.OK;
    private volatile int exitReason = -1;
    private volatile int exitCode;

    public synchronized void onNativeError(int code) {
        if (code != MkxpErrorCode.OK) {
            errorCode = code;
        }
    }

    public synchronized void onNativeExit(int reason, int code) {
        exitReason = reason;
        exitCode = code;
    }

    public synchronized boolean hasError() {
        return errorCode != MkxpErrorCode.OK;
    }

    public synchronized int lastErrorCode() {
        return errorCode;
    }

    public synchronized int lastExitReason() {
        return exitReason;
    }

    public synchronized int lastExitCode() {
        return exitCode;
    }

    /**
     * Returns the diagnostic error code to record in onDestroy(), or OK when
     * no error occurred. A destroy timeout without a delivered callback still
     * maps to ENGINE_STUCK because the engine failed to join.
     */
    public synchronized int diagnosticCode(boolean joined) {
        if (errorCode != MkxpErrorCode.OK) return errorCode;
        if (exitReason == MkxpExitReason.EXIT_STUCK) return MkxpErrorCode.ENGINE_STUCK;
        if (exitReason >= 0 && MkxpExitReason.isFailureExit(exitReason, exitCode)) {
            return MkxpExitReason.errorCodeFor(exitReason, exitCode);
        }
        return joined ? MkxpErrorCode.OK : MkxpErrorCode.ENGINE_STUCK;
    }
}
