package com.core.mkxp;

/** Exit reason values shared with android/platform/mkxp_host_contract.h. */
public final class MkxpExitReason {
    private MkxpExitReason() {}

    public static final int EXIT_NORMAL = 0;
    public static final int EXIT_USER_REQUESTED = 1;
    public static final int EXIT_SCRIPT_ERROR = 2;
    public static final int EXIT_STARTUP_FAILED = 3;
    public static final int EXIT_DESTROYED = 4;
    public static final int EXIT_STUCK = 5;

    public static boolean isUserRequested(int reason) {
        return reason == EXIT_USER_REQUESTED;
    }

    public static boolean isNormalScriptExit(int reason, int exitCode) {
        return reason == EXIT_NORMAL && exitCode == 0;
    }

    /**
     * True for a user return or a normal script end. These must finish without
     * a failure panel and record a normal termination.
     */
    public static boolean isSuccessfulExit(int reason, int exitCode) {
        return isUserRequested(reason) || isNormalScriptExit(reason, exitCode);
    }

    public static boolean isDestroyed(int reason) {
        return reason == EXIT_DESTROYED;
    }

    /** True for an abnormal runtime/startup exit that should surface an error. */
    public static boolean isFailureExit(int reason, int exitCode) {
        return !isSuccessfulExit(reason, exitCode) && !isDestroyed(reason);
    }

    /** Maps an exit reason/code pair to a stable diagnostic error code. */
    public static int errorCodeFor(int reason, int exitCode) {
        if (reason == EXIT_STUCK) return MkxpErrorCode.ENGINE_STUCK;
        if (reason == EXIT_SCRIPT_ERROR) {
            if (isEngineErrorCode(exitCode)) return exitCode;
            return MkxpErrorCode.ENGINE_SCRIPT_RUNTIME_ERROR;
        }
        if (reason == EXIT_STARTUP_FAILED) {
            if (isKnownErrorCode(exitCode)) return exitCode;
            return MkxpErrorCode.ENGINE_NATIVE_RUNTIME_ERROR;
        }
        if (isKnownErrorCode(exitCode) && exitCode != MkxpErrorCode.OK) return exitCode;
        return MkxpErrorCode.ENGINE_NATIVE_RUNTIME_ERROR;
    }

    public static String nameOf(int reason) {
        switch (reason) {
            case EXIT_NORMAL: return "EXIT_NORMAL";
            case EXIT_USER_REQUESTED: return "EXIT_USER_REQUESTED";
            case EXIT_SCRIPT_ERROR: return "EXIT_SCRIPT_ERROR";
            case EXIT_STARTUP_FAILED: return "EXIT_STARTUP_FAILED";
            case EXIT_DESTROYED: return "EXIT_DESTROYED";
            case EXIT_STUCK: return "EXIT_STUCK";
            default: return "UNKNOWN";
        }
    }

    private static boolean isEngineErrorCode(int code) {
        return code >= MkxpErrorCode.ENGINE_SDL_INIT_FAILED
                && code <= MkxpErrorCode.ENGINE_ABORTED;
    }

    private static boolean isKnownErrorCode(int code) {
        return (code >= MkxpErrorCode.INVALID_ARGUMENT
                && code <= MkxpErrorCode.HOST_STARTUP_TIMEOUT) || isEngineErrorCode(code);
    }
}
