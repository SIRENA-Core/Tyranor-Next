package com.core.mkxp;

/**
 * Thread-safe coordinator for the blocking native message box callback.
 *
 * The native engine thread calls {@link #show} and blocks until the UI dialog
 * finishes; the Activity main thread calls {@link #destroy()} in onDestroy
 * before joining the native thread. This wrapper closes the race between a
 * late show() and close()/destroy():
 *  - at most one dialog can be pending;
 *  - a show requested after destroy()/close() returns -1 immediately;
 *  - close() sets the closed flag, releases any active delegate dialog and
 *    waits (re-issuing delegate.close() if a show was just entering) until no
 *    show() is in flight, so after close() returns no late delegate.show() can
 *    still be called or left pending.
 *
 * The Activity only calls destroy()/close() from the main thread. The
 * volatile destroyed flag is read from the native callback thread.
 */
public final class MkxpMessageBox {
    public interface Delegate {
        int show(String title, String message, int[] flags, int[] ids, String[] labels,
                 boolean allowSingleButtonCancel, int failureResult);

        void close();
    }

    private final Delegate delegate;
    private final Runnable beforeDelegateShow;
    private final Object lock = new Object();
    private volatile boolean destroyed;
    private boolean closed;
    private boolean closing;
    private boolean closeCompleted;
    private int activeShows;

    public MkxpMessageBox(Delegate delegate) {
        this(delegate, null);
    }

    /** Package-private test seam executed after reserving the show slot. */
    MkxpMessageBox(Delegate delegate, Runnable beforeDelegateShow) {
        if (delegate == null) throw new IllegalArgumentException("delegate must not be null");
        this.delegate = delegate;
        this.beforeDelegateShow = beforeDelegateShow;
    }

    public int show(String title, String message, int[] flags, int[] ids, String[] labels,
                    boolean allowSingleButtonCancel, int failureResult) {
        synchronized (lock) {
            if (destroyed || closed || activeShows != 0) return -1;
            activeShows++;
        }
        try {
            if (beforeDelegateShow != null) beforeDelegateShow.run();
            synchronized (lock) {
                if (destroyed || closed) return -1;
            }
            return delegate.show(title, message, flags, ids, labels,
                    allowSingleButtonCancel, failureResult);
        } finally {
            synchronized (lock) {
                activeShows--;
                lock.notifyAll();
            }
        }
    }

    /** Main thread: prevent new dialogs and release a currently blocked show(). */
    public void close() {
        synchronized (lock) {
            if (closed) {
                while (closing && !closeCompleted) {
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                return;
            }
            closed = true;
            closing = true;
        }
        boolean completed = false;
        boolean firstClose = true;
        try {
            while (true) {
                if (!firstClose) {
                    synchronized (lock) {
                        if (activeShows == 0) {
                            closeCompleted = true;
                            closing = false;
                            lock.notifyAll();
                            completed = true;
                            return;
                        }
                    }
                }
                delegate.close();
                firstClose = false;
                synchronized (lock) {
                    if (activeShows == 0) {
                        closeCompleted = true;
                        closing = false;
                        lock.notifyAll();
                        completed = true;
                        return;
                    }
                    try {
                        lock.wait(10L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        } finally {
            if (!completed) {
                synchronized (lock) {
                    closing = false;
                    if (activeShows == 0) closeCompleted = true;
                    lock.notifyAll();
                }
            }
        }
    }

    /** Marks the host destroyed (volatile for the native callback thread). */
    public void destroy() {
        destroyed = true;
        close();
    }

    public boolean isDestroyed() {
        return destroyed;
    }

    public boolean isClosed() {
        synchronized (lock) {
            return closed;
        }
    }

    public boolean isIdle() {
        synchronized (lock) {
            return activeShows == 0;
        }
    }

    /** Test/diagnostic helper: waits until no show() is in flight. */
    public boolean awaitIdle(long timeoutMs) {
        final long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        synchronized (lock) {
            while (activeShows != 0) {
                final long remaining = deadline - System.nanoTime();
                if (remaining <= 0L) return false;
                try {
                    lock.wait(Math.max(1L, remaining / 1_000_000L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return true;
        }
    }
}
