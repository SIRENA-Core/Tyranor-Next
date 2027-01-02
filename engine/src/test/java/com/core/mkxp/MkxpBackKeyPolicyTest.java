package com.core.mkxp;

import android.view.InputDevice;
import android.view.KeyEvent;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * JVM contract for the mkxp-z back-key policy:
 *  - dispatchKeyEvent and onBackPressed share one logical press handler;
 *  - mouse side-button BACK, repeat DOWN and UP/MULTIPLE never count;
 *  - startup failure exits on the first press;
 *  - cancelling pad editing consumes the press without arming the window.
 */
public final class MkxpBackKeyPolicyTest {
    private static final int KEYBOARD = InputDevice.SOURCE_KEYBOARD;
    private static final int MOUSE = InputDevice.SOURCE_MOUSE;

    private static final class Recorder implements MkxpBackKeyPolicy.Callbacks {
        boolean startupFailed;
        boolean editing;
        boolean shouldExit;
        final List<String> events = new ArrayList<>();

        @Override public boolean startupFailed() { return startupFailed; }
        @Override public boolean cancelEditing() {
            if (editing) events.add("cancel-edit");
            return editing;
        }
        @Override public boolean shouldExit() {
            events.add("should-exit");
            return shouldExit;
        }
        @Override public void exitFromStartupFailure() { events.add("exit-startup-failure"); }
        @Override public void exitFromDoubleBack() { events.add("exit-double-back"); }
    }

    @Test public void backKeyClassificationMatchesHostContract() {
        assertEquals(MkxpBackKeyPolicy.KeyAction.IGNORE,
                MkxpBackKeyPolicy.classifyKeyEvent(false, KEYBOARD,
                        KeyEvent.ACTION_DOWN, 0, false));
        assertEquals(MkxpBackKeyPolicy.KeyAction.HANDLE_BACK,
                MkxpBackKeyPolicy.classifyKeyEvent(true, KEYBOARD,
                        KeyEvent.ACTION_DOWN, 0, false));
        // Long-press repeats never re-arm or exit on their own.
        assertEquals(MkxpBackKeyPolicy.KeyAction.CONSUME,
                MkxpBackKeyPolicy.classifyKeyEvent(true, KEYBOARD,
                        KeyEvent.ACTION_DOWN, 1, false));
        // UP and MULTIPLE are swallowed so the framework cannot call onBackPressed.
        assertEquals(MkxpBackKeyPolicy.KeyAction.CONSUME,
                MkxpBackKeyPolicy.classifyKeyEvent(true, KEYBOARD,
                        KeyEvent.ACTION_UP, 0, false));
        assertEquals(MkxpBackKeyPolicy.KeyAction.CONSUME,
                MkxpBackKeyPolicy.classifyKeyEvent(true, KEYBOARD,
                        KeyEvent.ACTION_MULTIPLE, 0, false));
        // Mouse side-button BACK stays silent in both directions.
        assertEquals(MkxpBackKeyPolicy.KeyAction.CONSUME,
                MkxpBackKeyPolicy.classifyKeyEvent(true, MOUSE,
                        KeyEvent.ACTION_DOWN, 0, false));
        assertEquals(MkxpBackKeyPolicy.KeyAction.CONSUME,
                MkxpBackKeyPolicy.classifyKeyEvent(true, MOUSE,
                        KeyEvent.ACTION_UP, 0, false));
        // SDL trap-back hint leaves BACK to the native SDL path.
        assertEquals(MkxpBackKeyPolicy.KeyAction.PASS_TO_SDL,
                MkxpBackKeyPolicy.classifyKeyEvent(true, KEYBOARD,
                        KeyEvent.ACTION_DOWN, 0, true));
    }

    @Test public void firstPressArmsWindowAndSecondPressExits() {
        Recorder recorder = new Recorder();
        recorder.shouldExit = false;
        MkxpBackKeyPolicy.handleBackPress(recorder);
        assertEquals(List.of("should-exit"), recorder.events);
        recorder.events.clear();
        recorder.shouldExit = true;
        MkxpBackKeyPolicy.handleBackPress(recorder);
        assertEquals(List.of("should-exit", "exit-double-back"), recorder.events);
    }

    @Test public void startupFailureExitsOnFirstPressWithoutTouchingWindow() {
        Recorder recorder = new Recorder();
        recorder.startupFailed = true;
        recorder.shouldExit = true;
        MkxpBackKeyPolicy.handleBackPress(recorder);
        assertEquals(List.of("exit-startup-failure"), recorder.events);
    }

    @Test public void cancellingPadEditingConsumesPressWithoutArmingWindow() {
        Recorder recorder = new Recorder();
        recorder.editing = true;
        recorder.shouldExit = true;
        MkxpBackKeyPolicy.handleBackPress(recorder);
        assertEquals(List.of("cancel-edit"), recorder.events);
        assertTrue(recorder.events.stream().noneMatch("should-exit"::equals));
    }
}
