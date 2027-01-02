package com.core.siglus;

import com.core.games.MultiTouchWheelTracker;

/** Siglus 触摸状态。宿主负责坐标映射、延迟回调和会话可用性。 */
final class SiglusTouchInput {
    static final long LEFT_PRESS_DELAY_MS = 50L;
    private static final int WHEEL_DELTA_NOTCH = 120;

    private final SiglusHost host;
    private final MultiTouchWheelTracker wheel = new MultiTouchWheelTracker();
    private boolean active;
    private boolean leftPressPending;
    private boolean leftPressed;
    private double downX, downY;
    private double x, y;

    SiglusTouchInput(SiglusHost host) {
        this.host = host;
    }

    void down(double x, double y) {
        cancel();
        active = true;
        leftPressPending = true;
        downX = x;
        downY = y;
        this.x = x;
        this.y = y;
    }

    void pressPending() {
        if (!active || !leftPressPending) return;
        leftPressPending = false;
        leftPressed = true;
        host.touch(0, downX, downY);
        if (x != downX || y != downY) host.touch(1, x, y);
    }

    void pointerDown(int count, float averageY) {
        if (!active) return;
        if (wheel.onPointerDown(count, averageY)) {
            leftPressPending = false;
            releaseLeft();
        }
    }

    void move(double x, double y, float averageY) {
        if (!active) return;
        if (wheel.wheelActive()) {
            int steps = wheel.onMove(averageY);
            if (steps != 0) host.mouseWheel(steps * WHEEL_DELTA_NOTCH);
        } else if (!wheel.gestureWasMultiTouch()) {
            this.x = x;
            this.y = y;
            if (leftPressed) host.touch(1, x, y);
        }
    }

    void pointerUp(int remainingCount, float remainingAverageY) {
        if (active) wheel.onPointerUp(remainingCount, remainingAverageY);
    }

    void up(double x, double y) {
        if (!active) return;
        this.x = x;
        this.y = y;
        if (wheel.gestureWasMultiTouch()) {
            if (!wheel.wheelUsed()) host.rightClick(x, y);
        } else {
            pressPending();
            if (leftPressed) {
                leftPressed = false;
                host.touch(2, x, y);
            }
        }
        cancel();
    }

    void cancel() {
        active = false;
        leftPressPending = false;
        releaseLeft();
        wheel.reset();
    }

    private void releaseLeft() {
        if (!leftPressed) return;
        leftPressed = false;
        host.touch(3, x, y);
    }
}
