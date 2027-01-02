package com.core.mkxp;

import android.view.Surface;

/**
 * JNI surface implemented by android/platform/mkxp_jni.cpp.
 *
 * Callback methods are invoked on native threads. The host must post
 * onFirstFrame/onError/onExit to its main thread and let its session gate
 * filter them again (native already filters once). onMessageBox is invoked
 * synchronously on the native thread and blocks it until SdlMessageBox
 * returns; the host must call SdlMessageBox.close() on the main thread before
 * nativeDestroy() to release a pending wait.
 */
public final class NativeMkxp {
    private NativeMkxp() {}

    private static boolean loaded;

    /** Loads libmkxp-z.so from the verified runtime pack absolute path. */
    public static synchronized void load(String absolutePath) {
        if (loaded) return;
        if (absolutePath == null || absolutePath.isEmpty()) {
            throw new UnsatisfiedLinkError("mkxp library path is empty");
        }
        System.load(absolutePath);
        loaded = true;
    }

    /** Called after SDLActivity.loadLibraries() loaded libSDL2_mkxp.so then libmkxp-z.so. */
    public static synchronized void markLoaded() {
        loaded = true;
    }

    public interface Callback {
        void onFirstFrame(String sessionId, long surfaceGeneration);

        void onError(String sessionId, long surfaceGeneration, int errorCode, String stage);

        void onExit(String sessionId, long surfaceGeneration, int exitReason, int exitCode);

        int onMessageBox(String sessionId, String title, String message, int flags);
    }

    public static native int nativeCreate(
            String sessionId,
            String gameRoot,
            String overlayRoot,
            String runtimeRoot,
            String[] rtpRoots,
            String[] fontRoots,
            String[] preloadScripts,
            String[] rubyLoadpaths,
            int rgssMode,
            String managedConfigJson,
            String windowTitle,
            int width,
            int height);

    public static native boolean nativeStart();

    public static native void nativeSetCallback(Callback callback);

    public static native boolean nativeAttachSurface(
            Surface surface, long generation, int width, int height);

    public static native boolean nativeDetachSurface(long generation);

    public static native boolean nativePause();

    public static native boolean nativeResume();

    public static native boolean nativeRequestExit();

    /**
     * Marks the session destroyed, requests exit and waits up to 5 s
     * (MkxpShutdownState.NATIVE_DESTROY_TIMEOUT_MS, covering the ~3 s C++ entry
     * ack wait so ENGINE_STUCK/EXIT_STUCK can be delivered) for the SDLMain/engine
     * entry to finish. Returns false when the engine is stuck; the caller must
     * terminate the process instead of joining the SDL thread.
     */
    public static native boolean nativeDestroy();

    public static native boolean nativeSendKey(int scancode, boolean down);

    public static native boolean nativeSendTouch(int phase, float x, float y);

    public static native boolean nativeSendMouseButton(int button, boolean down);

    public static native boolean nativeSendMouseMove(float x, float y);
}
