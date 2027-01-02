package com.core.mkxp;

import android.view.InputDevice;
import android.view.KeyEvent;

/**
 * Pure decision logic for MkxpActivity's system back handling.
 *
 * Both entry points share this logic so a back press is never counted twice:
 *  - dispatchKeyEvent (physical / navigation keys and keyboard BACK),
 *  - onBackPressed (gesture / null-view fallback).
 *
 * The 500ms double-back window itself is owned by
 * {@link com.core.engine.DoubleBackExit}; this class only orders the
 * mkxp-specific pre-checks (mouse side-button BACK, SDL trap-back hint,
 * startup failure panel, virtual-pad edit cancel) before consulting
 * shouldExit(). No exit is triggered before those checks, so cancelling an
 * edit or a mouse side-button BACK never arms the double-back window.
 */
public final class MkxpBackKeyPolicy {
    private MkxpBackKeyPolicy() {}

    /** What dispatchKeyEvent should do with a BACK key event. */
    public enum KeyAction {
        /** Not KEYCODE_BACK; continue with normal input handling. */
        IGNORE,
        /** SDL_ANDROID_TRAP_BACK_BUTTON: let SDL / the view hierarchy consume it. */
        PASS_TO_SDL,
        /** Consume silently without counting or forwarding. */
        CONSUME,
        /** One logical back press: run {@link #handleBackPress}. */
        HANDLE_BACK
    }

    public interface Callbacks {
        boolean startupFailed();

        /** True when the input remapper consumed BACK to cancel pad editing. */
        boolean cancelEditing();

        /** Delegates to DoubleBackExit.shouldExit(activity). */
        boolean shouldExit();

        /** startupFailed: leave immediately without waiting for a second back. */
        void exitFromStartupFailure();

        /** Second back within the window: request native exit and finish. */
        void exitFromDoubleBack();
    }

    /** Classifies one KeyEvent by its values (kept primitive for JVM tests). */
    public static KeyAction classifyKeyEvent(boolean isBackKey, int source, int action,
                                             int repeatCount, boolean trapBack) {
        if (!isBackKey) return KeyAction.IGNORE;
        // Mouse side-button BACK is consumed silently, never counted or sent
        // to SDL; this matches the SDL2 mouse handler and ONS.
        if ((source & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE) {
            return KeyAction.CONSUME;
        }
        if (trapBack) return KeyAction.PASS_TO_SDL;
        if (action == KeyEvent.ACTION_DOWN) {
            return repeatCount == 0 ? KeyAction.HANDLE_BACK : KeyAction.CONSUME;
        }
        // ACTION_UP / ACTION_MULTIPLE (and unknown actions) must never leak
        // out to the system and trigger a second onBackPressed().
        return KeyAction.CONSUME;
    }

    /**
     * One logical back press. The pre-checks run before shouldExit() and
     *  - startupFailed exits on the first press;
     *  - cancelling pad editing consumes the press without arming the window;
     *  - otherwise DoubleBackExit decides (shouldExit()).
     */
    public static void handleBackPress(Callbacks callbacks) {
        if (callbacks.startupFailed()) {
            callbacks.exitFromStartupFailure();
            return;
        }
        if (callbacks.cancelEditing()) return;
        if (callbacks.shouldExit()) callbacks.exitFromDoubleBack();
    }
}
