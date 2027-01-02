package com.core.mkxp;

/** Stable numeric error codes shared with android/platform/mkxp_host_contract.h. */
public final class MkxpErrorCode {
    private MkxpErrorCode() {}

    public static final int OK = 0;
    public static final int INVALID_ARGUMENT = 1;
    public static final int INVALID_SESSION = 2;
    public static final int INVALID_GAME_ROOT = 3;
    public static final int INVALID_OVERLAY_ROOT = 4;
    public static final int INVALID_RUNTIME_ROOT = 5;
    public static final int INVALID_RTP_ROOT = 6;
    public static final int INVALID_FONT_ROOT = 7;
    public static final int INVALID_PRELOAD_SCRIPT = 8;
    public static final int INVALID_RUBY_LOADPATH = 9;
    public static final int UNSUPPORTED_RGSS_MODE = 10;
    public static final int INVALID_CONFIG = 11;
    public static final int INVALID_WINDOW = 12;
    public static final int SESSION_CONFLICT = 13;
    public static final int ALREADY_STARTED = 14;
    public static final int ENGINE_LIBRARY_UNAVAILABLE = 15;
    /** Host-only startup timeout code; never emitted by native. */
    public static final int HOST_STARTUP_TIMEOUT = 16;

    public static final int ENGINE_SDL_INIT_FAILED = 20;
    public static final int ENGINE_WINDOW_CREATE_FAILED = 21;
    public static final int ENGINE_GL_INIT_FAILED = 22;
    public static final int ENGINE_AUDIO_INIT_FAILED = 23;
    public static final int ENGINE_RUBY_INIT_FAILED = 24;
    public static final int ENGINE_SCRIPT_LOAD_FAILED = 25;
    public static final int ENGINE_SCRIPT_RUNTIME_ERROR = 26;
    public static final int ENGINE_NATIVE_RUNTIME_ERROR = 27;
    public static final int ENGINE_STUCK = 28;
    public static final int ENGINE_ABORTED = 29;

    public static String nameOf(int code) {
        switch (code) {
            case OK: return "OK";
            case INVALID_ARGUMENT: return "INVALID_ARGUMENT";
            case INVALID_SESSION: return "INVALID_SESSION";
            case INVALID_GAME_ROOT: return "INVALID_GAME_ROOT";
            case INVALID_OVERLAY_ROOT: return "INVALID_OVERLAY_ROOT";
            case INVALID_RUNTIME_ROOT: return "INVALID_RUNTIME_ROOT";
            case INVALID_RTP_ROOT: return "INVALID_RTP_ROOT";
            case INVALID_FONT_ROOT: return "INVALID_FONT_ROOT";
            case INVALID_PRELOAD_SCRIPT: return "INVALID_PRELOAD_SCRIPT";
            case INVALID_RUBY_LOADPATH: return "INVALID_RUBY_LOADPATH";
            case UNSUPPORTED_RGSS_MODE: return "UNSUPPORTED_RGSS_MODE";
            case INVALID_CONFIG: return "INVALID_CONFIG";
            case INVALID_WINDOW: return "INVALID_WINDOW";
            case SESSION_CONFLICT: return "SESSION_CONFLICT";
            case ALREADY_STARTED: return "ALREADY_STARTED";
            case ENGINE_LIBRARY_UNAVAILABLE: return "ENGINE_LIBRARY_UNAVAILABLE";
            case HOST_STARTUP_TIMEOUT: return "HOST_STARTUP_TIMEOUT";
            case ENGINE_SDL_INIT_FAILED: return "ENGINE_SDL_INIT_FAILED";
            case ENGINE_WINDOW_CREATE_FAILED: return "ENGINE_WINDOW_CREATE_FAILED";
            case ENGINE_GL_INIT_FAILED: return "ENGINE_GL_INIT_FAILED";
            case ENGINE_AUDIO_INIT_FAILED: return "ENGINE_AUDIO_INIT_FAILED";
            case ENGINE_RUBY_INIT_FAILED: return "ENGINE_RUBY_INIT_FAILED";
            case ENGINE_SCRIPT_LOAD_FAILED: return "ENGINE_SCRIPT_LOAD_FAILED";
            case ENGINE_SCRIPT_RUNTIME_ERROR: return "ENGINE_SCRIPT_RUNTIME_ERROR";
            case ENGINE_NATIVE_RUNTIME_ERROR: return "ENGINE_NATIVE_RUNTIME_ERROR";
            case ENGINE_STUCK: return "ENGINE_STUCK";
            case ENGINE_ABORTED: return "ENGINE_ABORTED";
            default: return "UNKNOWN";
        }
    }
}
