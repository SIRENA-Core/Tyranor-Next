package org.tvp.krkrwgpu3;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.ArrayList;
import java.util.Arrays;
import org.junit.Test;

public class RendererArgsTest {
    private static ArrayList<String> args(String... values) {
        return new ArrayList<>(Arrays.asList(values));
    }

    @Test
    public void firstRenderOptionWinsAndSoftwareIsAccepted() {
        RendererArgs.Selection selection = RendererArgs.select(
                args("game.xp3", "-render=software", "-render=wgpu"), "wgpu");
        assertEquals("software", selection.requested);
        assertEquals("software", selection.effective);
    }

    @Test
    public void wgpuIsOnlyEffectiveWhenTheKernelDefaultSupportsIt() {
        RendererArgs.Selection selection = RendererArgs.select(
                args("game.xp3", "-render=wgpu"), "software");
        assertEquals("wgpu", selection.requested);
        assertEquals("software", selection.effective);
    }

    @Test
    public void bareOptionAndDoubleDashFollowNativeParsing() {
        RendererArgs.Selection selection = RendererArgs.select(
                args("game.xp3", "-render", "sw", "--", "-render=wgpu"), "wgpu");
        assertEquals("sw", selection.requested);
        assertEquals("software", selection.effective);
        assertNull(RendererArgs.select(args("game.xp3", "--", "-render=software"), "wgpu").requested);
    }

    @Test
    public void normalizedLongOptionAndUnknownValuesFallBackToDefault() {
        assertEquals("software", RendererArgs.select(
                args("--render=software"), "wgpu").effective);
        RendererArgs.Selection unknown = RendererArgs.select(args("-render=vulkan"), "wgpu");
        assertEquals("vulkan", unknown.requested);
        assertEquals("wgpu", unknown.effective);
    }

    @Test
    public void nullArgumentsAreIgnored() {
        RendererArgs.Selection selection = RendererArgs.select(
                args(null, "game.xp3", null, "-render=software", null), "wgpu");
        assertEquals("software", selection.effective);
    }
}
