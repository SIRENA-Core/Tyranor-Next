package com.core.gl;

import android.app.Activity;
import android.content.Intent;
import android.graphics.SurfaceTexture;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.TextureView;
import android.widget.FrameLayout;

import com.core.diagnostics.DiagnosticDetails;
import com.core.engine.EngineHostDiagnostic;
import com.core.engine.LaunchContract;

/** UI-thread owner of a separate display. The original view stays available for input and fallback. */
public final class FilterDisplay implements TextureView.SurfaceTextureListener {
    public interface Output extends ArtemisPerformanceOverlay.Source {
        void attachOutput(TextureDisplayWindow window, int width, int height);
        void detachOutput();
        boolean hasOutput();
        void release();
    }

    public static GraphicsFilterChain requested(Activity activity) {
        Intent intent = activity.getIntent();
        return GraphicsFilterGate.requestedChain(
                intent.getBooleanExtra(LaunchContract.GRAPHICS_FILTER_ENABLED, false),
                intent.getStringExtra(LaunchContract.GRAPHICS_FILTER_CHAIN));
    }

    public static boolean analyzer(Activity activity) {
        return activity.getIntent().getBooleanExtra(LaunchContract.GRAPHICS_FILTER_ANALYZER, false);
    }

    public static void recordFallback(Activity activity, Throwable cause) {
        EngineHostDiagnostic.ENGINE_GRAPHICS_PRESENTATION_FALLBACK.record(activity,
                DiagnosticDetails.fromException(cause));
    }

    private final Activity activity;
    private final Output output;
    private final TextureView view;
    private final Runnable firstFrame, fallback;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final FilterStartupBudget deadline = new FilterStartupBudget(30_000);
    private final ArtemisPerformanceOverlay overlay;
    private TextureDisplayWindow window;
    private boolean closed, presented, active;

    public FilterDisplay(Activity activity, FrameLayout parent, int index, Output output,
                         Runnable firstFrame, Runnable fallback) {
        this.activity = activity;
        this.output = output;
        this.firstFrame = firstFrame;
        this.fallback = fallback;
        overlay = analyzer(activity) ? new ArtemisPerformanceOverlay(activity, output) : null;
        view = new TextureView(activity);
        view.setSurfaceTextureListener(this);
        // SurfaceHolder callbacks can run inside ViewGroup.dispatchWindowVisibilityChanged.
        // Mutating its child array during that traversal can skip siblings or crash the window.
        main.post(() -> {
            if (!closed) parent.addView(view, index, new FrameLayout.LayoutParams(-1, -1));
        });
        deadline.arm(SystemClock.elapsedRealtime());
        deadline.pause(SystemClock.elapsedRealtime());
    }

    private final FilterOutputWatchdog watchdog = new FilterOutputWatchdog(5000,
            FilterOutputWatchdog.Liveness.PERSISTENT_OUTPUT);
    private final Runnable checkWindow = new Runnable() {
        @Override public void run() {
            if (closed || !active) return;
            if (watchdog.poll(SystemClock.elapsedRealtime(), false, false, true, output.hasOutput(),
                    presented, 0) == FilterOutputWatchdog.Decision.FALLBACK) {
                fail(new IllegalStateException("Filter window unavailable"));
                return;
            }
            if (window != null && !output.hasOutput()) {
                output.attachOutput(window, view.getWidth(), view.getHeight());
            }
            main.postDelayed(this, 1000);
        }
    };

    private final Runnable timeout = () -> fail(new IllegalStateException("Filter display timeout"));

    public void setActive(boolean value) {
        if (closed) return;
        active = value;
        main.removeCallbacks(checkWindow);
        if (value) main.postDelayed(checkWindow, 1000);
        else watchdog.poll(0, true, false, false, false, false, 0);
        main.removeCallbacks(timeout);
        long now = SystemClock.elapsedRealtime();
        if (value && deadline.isArmed()) {
            deadline.resume(now);
            main.postDelayed(timeout, deadline.remainingMs(now));
        } else if (!value) {
            deadline.pause(now);
        }
        if (overlay != null) {
            if (value && presented) overlay.show();
            else overlay.hide();
        }
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
        if (closed) return;
        window = new TextureDisplayWindow(texture);
        output.attachOutput(window, width, height);
    }

    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {
        if (window != null && window.texture == texture) output.attachOutput(window, width, height);
    }

    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
        if (window == null || window.texture != texture) return true;
        if (!closed) output.detachOutput();
        window.release();
        window = null;
        return false;
    }

    // Both proxies swap only after a game frame. A stale producer callback cannot reveal a new view.
    @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) {
        if (closed || presented || window == null || window.texture != texture) return;
        presented = true;
        deadline.cancel();
        main.removeCallbacks(timeout);
        if (overlay != null && active) overlay.show();
        firstFrame.run();
    }

    public void fail(Throwable failure) {
        if (closed || activity.isFinishing() || activity.isDestroyed()) return;
        recordFallback(activity, failure);
        fallback.run();
    }

    public void close() {
        if (closed) return;
        closed = true;
        main.removeCallbacks(checkWindow);
        main.removeCallbacks(timeout);
        if (overlay != null) overlay.hide();
        main.post(() -> {
            if (view.getParent() instanceof FrameLayout) ((FrameLayout) view.getParent()).removeView(view);
        });
        output.release();
    }
}
