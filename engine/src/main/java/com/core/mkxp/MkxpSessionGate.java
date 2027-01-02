package com.core.mkxp;

import java.util.HashSet;
import java.util.Set;

/**
 * Pure Java host session gate / startup timeout state machine.
 *
 * It mirrors the native SessionGate (android/platform/mkxp_host_contract.cpp)
 * and owns the host-only startup timeout:
 *  - first frame is accepted only for the current session, an activated
 *    surface generation (including a historical generation whose callback was
 *    accepted by native before the main thread saw a surface change), before
 *    any terminal state, exactly once;
 *  - errors/exits reject unknown/future generations but accept activated
 *    historical generations so native-accepted callbacks are never dropped by
 *    a surface generation change on the main thread;
 *  - pause/resume and surface recreation never re-arm first-frame delivery;
 *  - the 120 s startup timeout accumulates only while the host is resumed,
 *    focused and has no pending modal message box, and never resets on
 *    pause/resume;
 *  - dispose() makes every late callback stale.
 *
 * All methods are synchronized; lifecycle calls come from the main thread,
 * onMessageBox/modal accounting may come from the native message box thread.
 * Time is supplied by the caller (SystemClock.elapsedRealtimeNanos on device).
 */
public final class MkxpSessionGate {
    public static final long STARTUP_TIMEOUT_NANOS = 120_000_000_000L;

    public enum State { IDLE, PREPARED, RUNNING, PAUSED, EXITING, FAILED, EXITED, DESTROYED }

    public enum FirstFrameResult {
        ACCEPTED, STALE_SESSION, STALE_GENERATION, NO_SURFACE, ALREADY_DELIVERED, TERMINAL,
        SWAP_FAILED
    }

    public enum CallbackResult {
        ACCEPTED, STALE_SESSION, STALE_GENERATION, DUPLICATE, TERMINAL
    }

    private State state = State.IDLE;
    private String sessionId;
    private long lastGeneration;
    private long activeGeneration;
    private final Set<Long> activatedGenerations = new HashSet<>();
    private boolean surfaceAttached;
    private int surfaceWidth;
    private int surfaceHeight;
    private boolean firstFrameDelivered;
    private boolean errorDelivered;
    private boolean exitDelivered;
    private int lastErrorCode = MkxpErrorCode.OK;
    private int lastExitReason;
    private int lastExitCode;
    private boolean foreground;
    private boolean focused;
    private int modalCount;
    private long remainingTimeoutNanos = STARTUP_TIMEOUT_NANOS;
    private long lastClockNanos = -1L;
    private boolean timedOut;
    private boolean timeoutReported;

    public synchronized boolean begin(String sessionId) {
        if (state != State.IDLE) return false;
        if (sessionId == null || sessionId.isEmpty() || sessionId.length() > 128) return false;
        this.sessionId = sessionId;
        activatedGenerations.clear();
        state = State.PREPARED;
        return true;
    }

    public synchronized boolean markStarted() {
        if (state != State.PREPARED) return false;
        state = State.RUNNING;
        return true;
    }

    public synchronized boolean attachSurface(long generation, int width, int height) {
        if (state != State.PREPARED && state != State.RUNNING && state != State.PAUSED) return false;
        if (generation <= 0L || generation <= lastGeneration) return false;
        if (width < 0 || width > 8192 || height < 0 || height > 8192) return false;
        lastGeneration = generation;
        activeGeneration = generation;
        activatedGenerations.add(generation);
        surfaceAttached = true;
        surfaceWidth = width;
        surfaceHeight = height;
        return true;
    }

    public synchronized boolean detachSurface(long generation) {
        if (!surfaceAttached || generation != activeGeneration) return false;
        surfaceAttached = false;
        activeGeneration = 0L;
        return true;
    }

    public synchronized boolean pause() {
        if (state == State.PAUSED) return true;
        if (state != State.RUNNING) return false;
        state = State.PAUSED;
        return true;
    }

    public synchronized boolean resume() {
        if (state == State.RUNNING) return true;
        if (state != State.PAUSED) return false;
        state = State.RUNNING;
        return true;
    }

    public synchronized boolean requestExit() {
        if (state == State.EXITING) return true;
        if (state != State.PREPARED && state != State.RUNNING && state != State.PAUSED
                && state != State.FAILED) return false;
        state = State.EXITING;
        return true;
    }

    public synchronized void dispose() {
        state = State.DESTROYED;
        surfaceAttached = false;
        activeGeneration = 0L;
        firstFrameDelivered = true;
        exitDelivered = true;
        modalCount = 0;
        timeoutReported = true;
    }

    public synchronized FirstFrameResult onFirstFrame(String sessionId, long generation) {
        return onFirstFrame(sessionId, generation, true);
    }

    public synchronized FirstFrameResult onFirstFrame(String sessionId, long generation,
                                                     boolean swapSucceeded) {
        if (state == State.IDLE || state == State.DESTROYED) return FirstFrameResult.STALE_SESSION;
        if (this.sessionId == null || !this.sessionId.equals(sessionId)) {
            return FirstFrameResult.STALE_SESSION;
        }
        if (isTerminalLocked()) return FirstFrameResult.TERMINAL;
        if (!swapSucceeded) return FirstFrameResult.SWAP_FAILED;
        if (firstFrameDelivered) return FirstFrameResult.ALREADY_DELIVERED;
        if (generation == 0L || !activatedGenerations.contains(generation)) {
            if (!surfaceAttached && activatedGenerations.isEmpty()) {
                return FirstFrameResult.NO_SURFACE;
            }
            return FirstFrameResult.STALE_GENERATION;
        }
        firstFrameDelivered = true;
        return FirstFrameResult.ACCEPTED;
    }

    public synchronized CallbackResult onError(String sessionId, long generation, int errorCode) {
        if (!sessionMatchesLocked(sessionId)) return CallbackResult.STALE_SESSION;
        if (state == State.EXITED || state == State.EXITING) return CallbackResult.TERMINAL;
        if (errorDelivered) return CallbackResult.DUPLICATE;
        if (generation != 0L && !activatedGenerations.contains(generation)) {
            return CallbackResult.STALE_GENERATION;
        }
        errorDelivered = true;
        lastErrorCode = errorCode;
        if (state != State.DESTROYED) state = State.FAILED;
        return CallbackResult.ACCEPTED;
    }

    public synchronized CallbackResult onExit(String sessionId, long generation, int reason,
                                              int exitCode) {
        if (!sessionMatchesLocked(sessionId)) return CallbackResult.STALE_SESSION;
        if (exitDelivered || state == State.EXITED) return CallbackResult.DUPLICATE;
        if (generation != 0L && !activatedGenerations.contains(generation)) {
            return CallbackResult.STALE_GENERATION;
        }
        exitDelivered = true;
        lastExitReason = reason;
        lastExitCode = exitCode;
        state = State.EXITED;
        return CallbackResult.ACCEPTED;
    }

    public synchronized boolean canShowMessageBox(String sessionId) {
        return sessionMatchesLocked(sessionId) && state != State.DESTROYED
                && state != State.EXITED && state != State.EXITING;
    }

    public synchronized void modalBegin(long nowNanos) {
        accumulateLocked(nowNanos);
        modalCount++;
    }

    public synchronized void modalEnd(long nowNanos) {
        accumulateLocked(nowNanos);
        if (modalCount > 0) modalCount--;
    }

    public synchronized void setForeground(boolean foreground, long nowNanos) {
        accumulateLocked(nowNanos);
        this.foreground = foreground;
    }

    public synchronized void setFocused(boolean focused, long nowNanos) {
        accumulateLocked(nowNanos);
        this.focused = focused;
    }

    /** Advances timeout accounting; returns true once the 120 s limit is reached. */
    public synchronized boolean onClock(long nowNanos) {
        accumulateLocked(nowNanos);
        return timedOut;
    }

    /**
     * Consumes the timeout once so the Activity can call failStartup from the
     * main thread after any clock update (onResume, focus, modalEnd, ticker).
     */
    public synchronized boolean consumeTimedOut() {
        if (!timedOut || timeoutReported) return false;
        timeoutReported = true;
        return true;
    }

    public synchronized long remainingTimeoutNanos(long nowNanos) {
        accumulateLocked(nowNanos);
        return remainingTimeoutNanos;
    }

    public synchronized boolean isTimedOut() {
        return timedOut;
    }

    public synchronized boolean isStartupPending() {
        return !firstFrameDelivered && !errorDelivered && !timedOut
                && state != State.EXITED && state != State.DESTROYED;
    }

    /** True while waiting for the first frame, even after timedOut was set. */
    public synchronized boolean isAwaitingFirstFrame() {
        return !firstFrameDelivered && !errorDelivered
                && state != State.EXITED && state != State.DESTROYED
                && state != State.FAILED && state != State.EXITING;
    }

    public synchronized State state() { return state; }

    /** True after FAILED/EXITING/EXITED/DESTROYED; late native rejects are ignored. */
    public synchronized boolean isTerminal() {
        return isTerminalLocked() || state == State.EXITING;
    }

    /** True when the generation was previously attached for this session. */
    public synchronized boolean isActivatedGeneration(long generation) {
        return generation > 0L && activatedGenerations.contains(generation);
    }
    public synchronized String sessionId() { return sessionId; }
    public synchronized boolean hasSurface() { return surfaceAttached; }
    public synchronized long activeSurfaceGeneration() {
        return surfaceAttached ? activeGeneration : 0L;
    }
    public synchronized long lastSurfaceGeneration() { return lastGeneration; }
    public synchronized int surfaceWidth() { return surfaceWidth; }
    public synchronized int surfaceHeight() { return surfaceHeight; }
    public synchronized boolean firstFrameDelivered() { return firstFrameDelivered; }
    public synchronized boolean errorDelivered() { return errorDelivered; }
    public synchronized boolean exitDelivered() { return exitDelivered; }
    public synchronized int lastErrorCode() { return lastErrorCode; }
    public synchronized int lastExitReason() { return lastExitReason; }
    public synchronized int lastExitCode() { return lastExitCode; }
    public synchronized int modalCount() { return modalCount; }

    private boolean sessionMatchesLocked(String sessionId) {
        return state != State.IDLE && state != State.DESTROYED
                && this.sessionId != null && this.sessionId.equals(sessionId);
    }

    private boolean isTerminalLocked() {
        return state == State.DESTROYED || state == State.EXITED || state == State.EXITING
                || state == State.FAILED;
    }

    private boolean clockActiveLocked() {
        if (!foreground || !focused || modalCount != 0) return false;
        /* Count only after markStarted() reached RUNNING (PAUSED is a pause of
         * an already-started session); PREPARED before engine start never counts. */
        if (state != State.RUNNING && state != State.PAUSED) return false;
        return !firstFrameDelivered && !errorDelivered && !timedOut;
    }

    private void accumulateLocked(long nowNanos) {
        if (lastClockNanos < 0L) {
            lastClockNanos = nowNanos;
            return;
        }
        if (nowNanos > lastClockNanos && clockActiveLocked()) {
            long elapsed = nowNanos - lastClockNanos;
            if (elapsed >= remainingTimeoutNanos) {
                remainingTimeoutNanos = 0L;
                timedOut = true;
            } else {
                remainingTimeoutNanos -= elapsed;
            }
        }
        lastClockNanos = nowNanos;
    }
}
