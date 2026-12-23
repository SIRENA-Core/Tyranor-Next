package com.core.games;

import com.core.gl.GraphicsOutputSize;

/**
 * One integer viewport shared by presentation and touch mapping. No Android state.
 * The default path fits proportionally only; the classic view's near-integer scale
 * preference is intentionally not applied here (the chain output is already
 * high-resolution, and both presentation and touch must agree on one rect).
 */
public final class FramebufferViewport {
    final int sourceWidth, sourceHeight, surfaceWidth, surfaceHeight;
    public final int left, top, width, height;

    private FramebufferViewport(int sw, int sh, int dw, int dh, int w, int h) {
        sourceWidth = sw; sourceHeight = sh; surfaceWidth = dw; surfaceHeight = dh;
        width = w; height = h; left = (dw - w) / 2; top = (dh - h) / 2;
    }

    static FramebufferViewport fit(int sw, int sh, int dw, int dh) {
        GraphicsOutputSize.Size size = GraphicsOutputSize.fit(sw, sh, dw, dh);
        return size == null ? null : new FramebufferViewport(sw, sh, dw, dh, size.width, size.height);
    }

    /** Rounded fit, optionally with whole-pixel scaling and symmetric cropping at 1x. */
    public static FramebufferViewport rounded(int sw, int sh, int dw, int dh, boolean integer) {
        if (sw <= 0 || sh <= 0 || dw <= 0 || dh <= 0) return null;
        float scale = Math.min(dw / (float) sw, dh / (float) sh);
        if (integer) scale = Math.max(1f, (float) Math.floor(scale));
        return new FramebufferViewport(sw, sh, dw, dh, Math.round(sw * scale), Math.round(sh * scale));
    }

    /** Map view coordinates to engine frame pixels, clamped into the frame exactly
     * like the classic view (last pixel inclusive), in double precision. */
    int[] toSource(float x, float y) {
        double sx = Math.max(0, Math.min(sourceWidth - 1, (x - left) * sourceWidth / (double) width));
        double sy = Math.max(0, Math.min(sourceHeight - 1, (y - top) * sourceHeight / (double) height));
        return new int[] {(int) sx, (int) sy};
    }
}
