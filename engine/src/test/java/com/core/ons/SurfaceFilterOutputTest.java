package com.core.ons;

import com.core.gl.GraphicsFilterChain;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public final class SurfaceFilterOutputTest {
    private static GraphicsFilterChain chain(boolean active) {
        return GraphicsFilterChain.of(Arrays.asList(
                new GraphicsFilterChain.Step("s", true),
                new GraphicsFilterChain.Step("vnsr_c08_x2", active)));
    }

    @Test public void onlyActiveNativeUpscaleReducesLargeProducerBuffers() {
        assertEquals(1, SurfaceFilterOutput.divisor(chain(false), 2944, 1840));
        assertEquals(1, SurfaceFilterOutput.divisor(chain(true), 1920, 1080));
        assertEquals(2, SurfaceFilterOutput.divisor(chain(true), 2944, 1840));
        assertEquals(2, SurfaceFilterOutput.divisor(chain(true), 1840, 2944));
    }
}
