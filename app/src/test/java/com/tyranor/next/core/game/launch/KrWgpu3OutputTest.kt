package com.tyranor.next.core.game.launch

import org.junit.Assert.assertEquals
import org.junit.Test

class KrWgpu3OutputTest {
    @Test fun defaultsAndLegacyValuesUseWgpu() {
        for (value in listOf("", "wgpu", "WGPU", "opengl", "gl", "vulkan", "gpu", "other")) {
            assertEquals(KrWgpu3Output("wgpu"), KrWgpu3Output.resolve(value))
        }
    }

    @Test fun softwareAndAliasesStaySoftware() {
        for (value in listOf("software", " SW ", "Software")) {
            assertEquals(KrWgpu3Output("software"), KrWgpu3Output.resolve(value))
        }
    }
}
