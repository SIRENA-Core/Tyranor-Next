package com.core.siglus;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class SiglusTouchInputTest {
    private final RecordingHost host = new RecordingHost();
    private final SiglusTouchInput input = new SiglusTouchInput(host);

    @Test public void shortTapPressesAtOriginalPositionAndReleasesAtLatestPosition() {
        input.down(10, 20);
        assertTrue(host.events.isEmpty());
        input.up(30, 40);
        input.pressPending();
        input.up(30, 40);
        expect("touch 0 10.0 20.0", "touch 1 30.0 40.0", "touch 2 30.0 40.0");
    }

    @Test public void stationaryShortTapEmitsOneLeftClickWithoutMove() {
        input.down(10, 20);
        input.up(10, 20);
        input.pressPending();
        expect("touch 0 10.0 20.0", "touch 2 10.0 20.0");
    }

    @Test public void shortTapWithMoveBeforeReleaseStartsAtOriginalPosition() {
        input.down(10, 20);
        input.move(10, 200, 200);
        assertTrue(host.events.isEmpty());
        input.up(10, 240);
        expect("touch 0 10.0 20.0", "touch 1 10.0 240.0", "touch 2 10.0 240.0");
    }

    @Test public void fastMovementBeforeDelayStartsDragAtOriginalPosition() {
        input.down(10, 20);
        input.move(100, 20, 20);
        input.move(300, 20, 20);
        assertTrue(host.events.isEmpty());
        input.pressPending();
        input.pressPending();
        expect("touch 0 10.0 20.0", "touch 1 300.0 20.0");
        input.move(50, 60, 60);
        input.up(70, 80);
        expect("touch 0 10.0 20.0", "touch 1 300.0 20.0",
                "touch 1 50.0 60.0", "touch 2 70.0 80.0");
    }

    @Test public void delayedPressAtOriginalPositionDoesNotEmitMove() {
        input.down(10, 20);
        input.move(30, 40, 40);
        input.move(10, 20, 20);
        input.pressPending();
        input.pressPending();
        input.up(10, 20);
        expect("touch 0 10.0 20.0", "touch 2 10.0 20.0");
    }

    @Test public void twoFingerTapEmitsOnlyRightClick() {
        input.down(10, 20);
        input.move(30, 40, 40);
        input.pointerDown(2, 100);
        input.pressPending();
        input.pointerUp(1, 120);
        input.up(30, 40);
        input.pressPending();
        expect("right 30.0 40.0");
    }

    @Test public void lateSecondFingerCancelsHeldLeftBeforeRightClick() {
        input.down(10, 20);
        input.pressPending();
        input.pointerDown(2, 100);
        input.pointerUp(1, 120);
        input.up(30, 40);
        expect("touch 0 10.0 20.0", "touch 3 10.0 20.0", "right 30.0 40.0");
    }

    @Test public void wheelUses120UnitsPer48PixelsAndSuppressesRightClick() {
        input.down(10, 20);
        input.pointerDown(2, 100);
        input.move(10, 116, 124);
        input.move(10, 140, 148);
        input.move(10, 44, 52);
        input.pointerUp(1, 44);
        input.move(10, 500, 500);
        input.up(10, 500);
        expect("wheel 120", "wheel -240");
    }

    @Test public void lateSecondFingerCancelsHeldLeftBeforeWheel() {
        input.down(10, 20);
        input.move(30, 40, 40);
        input.pressPending();
        input.pointerDown(2, 100);
        input.move(30, 100, 148);
        input.pointerUp(1, 100);
        input.up(30, 100);
        expect("touch 0 10.0 20.0", "touch 1 30.0 40.0",
                "touch 3 30.0 40.0", "wheel 120");
    }

    @Test public void subNotchMovementStillCountsAsTwoFingerTap() {
        input.down(10, 20);
        input.pointerDown(2, 100);
        input.move(10, 40, 130);
        input.pointerUp(1, 20);
        input.up(10, 20);
        expect("right 10.0 20.0");
    }

    @Test public void additionalFingerAndLiftReanchorWithoutPhantomWheel() {
        input.down(10, 20);
        input.pointerDown(2, 100);
        input.pointerDown(3, 500);
        input.move(10, 20, 500);
        input.pointerUp(2, 900);
        input.move(10, 20, 900);
        input.move(10, 20, 948);
        input.pointerUp(1, 100);
        input.move(10, 20, 500);
        input.up(10, 20);
        expect("wheel 120");
    }

    @Test public void returningToTwoFingersStartsNewWheelAnchor() {
        input.down(10, 20);
        input.pointerDown(2, 100);
        input.move(10, 20, 148);
        input.pointerUp(1, 100);
        input.pointerDown(2, 500);
        input.move(10, 20, 452);
        input.up(10, 20);
        expect("wheel 120", "wheel -120");
    }

    @Test public void cancelBeforeDelayCannotProduceClickLater() {
        input.down(10, 20);
        input.move(30, 40, 40);
        input.cancel();
        input.pressPending();
        input.move(50, 60, 60);
        input.up(10, 20);
        assertTrue(host.events.isEmpty());
    }

    @Test public void cancelBeforeDelayResetsOriginalPositionForNextGesture() {
        input.down(10, 20);
        input.move(30, 40, 40);
        input.cancel();
        input.pressPending();
        input.down(50, 60);
        input.move(70, 80, 80);
        input.pressPending();
        input.up(90, 100);
        expect("touch 0 50.0 60.0", "touch 1 70.0 80.0", "touch 2 90.0 100.0");
    }

    @Test public void cancelAfterDelayReleasesLeftOnlyOnce() {
        input.down(10, 20);
        input.pressPending();
        input.cancel();
        input.cancel();
        input.up(30, 40);
        expect("touch 0 10.0 20.0", "touch 3 10.0 20.0");
    }

    @Test public void cancelMultiTouchDoesNotTriggerMenuAndNextTapWorks() {
        input.down(10, 20);
        input.pointerDown(2, 100);
        input.cancel();
        input.up(10, 20);
        input.down(30, 40);
        input.up(30, 40);
        expect("touch 0 30.0 40.0", "touch 2 30.0 40.0");
    }

    @Test public void newDownCancelsStaleDragAndStartsCleanGesture() {
        input.down(10, 20);
        input.pressPending();
        input.move(20, 30, 30);
        input.down(30, 40);
        input.move(50, 60, 60);
        input.up(70, 80);
        expect("touch 0 10.0 20.0", "touch 1 20.0 30.0", "touch 3 20.0 30.0",
                "touch 0 30.0 40.0", "touch 1 70.0 80.0", "touch 2 70.0 80.0");
    }

    @Test public void newDownBeforeDelayReplacesOriginalPosition() {
        input.down(10, 20);
        input.move(30, 40, 40);
        input.down(50, 60);
        input.move(70, 80, 80);
        input.pressPending();
        input.up(90, 100);
        expect("touch 0 50.0 60.0", "touch 1 70.0 80.0", "touch 2 90.0 100.0");
    }

    @Test public void eventsWithoutAcceptedDownCannotProduceInput() {
        input.pressPending();
        input.pointerDown(2, 100);
        input.move(10, 20, 200);
        input.pointerUp(1, 20);
        input.up(10, 20);
        assertTrue(host.events.isEmpty());
    }

    @Test public void extremeWheelSampleIsBoundedAndNonFiniteSampleIsIgnored() {
        input.down(10, 20);
        input.pointerDown(2, 100);
        input.move(10, 20, Float.NaN);
        input.move(10, 20, Float.POSITIVE_INFINITY);
        input.move(10, 20, Float.MAX_VALUE);
        input.up(10, 20);
        expect("wheel 1920");
    }

    private void expect(String... events) {
        assertEquals(Arrays.asList(events), host.events);
    }

    private static final class RecordingHost implements SiglusHost {
        final List<String> events = new ArrayList<>();

        @Override public void touch(int phase, double x, double y) {
            events.add("touch " + phase + " " + x + " " + y);
        }
        @Override public void rightClick(double x, double y) {
            events.add("right " + x + " " + y);
        }
        @Override public void mouseWheel(int deltaY) { events.add("wheel " + deltaY); }
        @Override public boolean matchesHandle(long value) { return false; }
        @Override public boolean step(int dtMs) { return false; }
        @Override public void keyEvent(int keyCode, String text, boolean repeat) {}
        @Override public void keyUp(int keyCode) {}
        @Override public void releaseKeys() {}
        @Override public void textInput(String text) {}
        @Override public void imePreedit(String text, int start, int end) {}
        @Override public void submitMessagebox(long handle, long requestId, long value) {}
        @Override public void close(Runnable afterStopped) {}
    }
}
