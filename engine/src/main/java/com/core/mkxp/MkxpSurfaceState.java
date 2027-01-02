package com.core.mkxp;

/**
 * Pure Java Surface generation / readiness state machine used by MkxpActivity.
 *
 * All methods are main-thread only. Every ready surfaceCreated() and ready
 * surfaceChanged() allocates a strictly increasing generation so a recreated
 * Surface never reuses a generation already consumed by the native SessionGate
 * (which rejects generation <= lastGeneration). surfaceDestroyed() clears the
 * active generation and native attachment; it does not reset the monotonic
 * counter, so the next surfaceCreated() gets a fresh generation.
 */
public final class MkxpSurfaceState {
    private long lastGeneration;
    private long activeGeneration;
    private long nativeAttachedGeneration;
    private boolean surfaceReady;
    private int width;
    private int height;

    /** Called from surfaceCreated(); allocates a new generation when ready. */
    public long onCreated(boolean ready, int width, int height) {
        if (!ready) {
            clearActive();
            return 0L;
        }
        lastGeneration++;
        activeGeneration = lastGeneration;
        nativeAttachedGeneration = 0L;
        surfaceReady = true;
        if (width > 0) this.width = width;
        if (height > 0) this.height = height;
        return activeGeneration;
    }

    /** Called from surfaceChanged(); allocates a new generation when ready. */
    public long onChanged(boolean ready, int width, int height) {
        if (!ready) {
            clearActive();
            return 0L;
        }
        lastGeneration++;
        activeGeneration = lastGeneration;
        nativeAttachedGeneration = 0L;
        surfaceReady = true;
        if (width > 0) this.width = width;
        if (height > 0) this.height = height;
        return activeGeneration;
    }

    /** Called from surfaceDestroyed(); returns the detached generation (0 if none). */
    public long onDestroyed() {
        final long previous = activeGeneration;
        clearActive();
        return previous;
    }

    private void clearActive() {
        surfaceReady = false;
        activeGeneration = 0L;
        nativeAttachedGeneration = 0L;
    }

    /** Records a successful nativeAttachSurface() for the active generation. */
    public void onNativeAttached(long generation) {
        if (generation > 0L && generation == activeGeneration) {
            nativeAttachedGeneration = generation;
        }
    }

    /** Records native detach / terminal surface teardown. */
    public void onNativeDetached(long generation) {
        if (generation == nativeAttachedGeneration) {
            nativeAttachedGeneration = 0L;
        }
    }

    public boolean isSurfaceReady() {
        return surfaceReady;
    }

    public long activeGeneration() {
        return activeGeneration;
    }

    public long lastGeneration() {
        return lastGeneration;
    }

    public long nativeAttachedGeneration() {
        return nativeAttachedGeneration;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    /** True when a ready surface still needs nativeAttachSurface(). */
    public boolean needsAttach() {
        return surfaceReady && activeGeneration > 0L
                && nativeAttachedGeneration != activeGeneration;
    }

    /** True only after the active generation was accepted by nativeAttachSurface(). */
    public boolean isAttached() {
        return surfaceReady && activeGeneration > 0L
                && nativeAttachedGeneration == activeGeneration;
    }

    /** Native resume/start is allowed only for an attached, valid active surface. */
    public boolean canResume() {
        return isAttached();
    }
}
