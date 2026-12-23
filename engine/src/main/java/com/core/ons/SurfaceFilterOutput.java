package com.core.ons;

import android.app.Activity;
import android.view.Surface;
import android.widget.FrameLayout;

import com.core.gl.FilterDisplay;
import com.core.gl.GraphicsFilterChain;
import com.core.gl.GraphicsFilterDefinitions;

import java.util.function.Consumer;

/** Non-SDL producer using the same OES consumer. Each binding owns a distinct input queue. */
public final class SurfaceFilterOutput implements OnsGraphicsProxy.Listener {
    private final OnsGraphicsProxy proxy;
    private final FilterDisplay display;

    public SurfaceFilterOutput(Activity activity, FrameLayout parent, GraphicsFilterChain chain,
                               Runnable presented, Runnable fallback) {
        proxy = new OnsGraphicsProxy(activity, chain, FilterDisplay.analyzer(activity), this);
        try {
            display = new FilterDisplay(activity, parent, 1, proxy, presented, fallback);
        } catch (RuntimeException | Error failure) {
            proxy.release();
            throw failure;
        }
    }

    /** Large windows would upscale already screen-sized buffers beyond the chain budget.
     * Keep the window aspect and apply the same ratio to native input coordinates. */
    public static int divisor(GraphicsFilterChain chain, int width, int height) {
        if ((long) width * height <= 1920L * 1080L || width < 2 || height < 2) return 1;
        for (GraphicsFilterChain.Step step : chain.steps()) {
            if (step.enabled && GraphicsFilterDefinitions.find(step.id).nativeScale == 2) return 2;
        }
        return 1;
    }

    public void prepare(int width, int height, Consumer<Surface> ready) {
        proxy.prepareProducer(width, height, ready);
    }

    public void setActive(boolean active) { display.setActive(active); }

    /** Call only after the host has stopped writing to the producer. */
    public void close() { display.close(); }

    @Override public void onOutputReady(OnsGraphicsProxy source) {}
    @Override public void onFirstFrame(OnsGraphicsProxy source) {}
    @Override public void onFailure(OnsGraphicsProxy source, RuntimeException failure) {
        display.fail(failure);
    }
}
