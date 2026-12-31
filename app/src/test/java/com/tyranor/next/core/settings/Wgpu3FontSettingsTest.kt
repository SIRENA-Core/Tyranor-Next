package com.tyranor.next.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** krkrwgpu3 字体缩放三级合并与覆盖规整（回显/保存共用）的回归。 */
class Wgpu3FontSettingsTest {

    @Test
    fun invalidOverrideFallsBackToValidNonDefaultGlobalThen100() {
        assertEquals("115", EngineSettingsStore.resolveKrWgpu3FontPercent("55", "115"))
        assertEquals("115", EngineSettingsStore.resolveKrWgpu3FontPercent("", "115"))
        assertEquals("115", EngineSettingsStore.resolveKrWgpu3FontPercent("NaN", "115"))
        assertEquals("115", EngineSettingsStore.resolveKrWgpu3FontPercent("126", "115"))
        assertEquals("115", EngineSettingsStore.resolveKrWgpu3FontPercent(" 115 ", "60"))
        assertEquals("100", EngineSettingsStore.resolveKrWgpu3FontPercent("55", "invalid"))
        assertEquals("100", EngineSettingsStore.resolveKrWgpu3FontPercent("55", ""))
    }

    @Test
    fun followGlobalAndExplicitValuesSurviveResolution() {
        assertEquals("115", EngineSettingsStore.resolveKrWgpu3FontPercent(null, "115"))
        assertEquals("100", EngineSettingsStore.resolveKrWgpu3FontPercent(null, "invalid"))
        assertEquals("100", EngineSettingsStore.resolveKrWgpu3FontPercent("100", "115"))
        assertEquals("60", EngineSettingsStore.resolveKrWgpu3FontPercent("60", "115"))
        assertEquals("125", EngineSettingsStore.resolveKrWgpu3FontPercent(null, "125"))
        assertEquals("100", EngineSettingsStore.resolveKrWgpu3FontPercent(null, "126"))
    }

    @Test
    fun hydrationAndSaveNormalizationPreserveFollowGlobal() {
        assertNull(EngineSettingsStore.normalizeKrWgpu3FontPercentOverride(null, "115"))
        assertEquals("115", EngineSettingsStore.normalizeKrWgpu3FontPercentOverride("55", "115"))
        assertEquals("115", EngineSettingsStore.normalizeKrWgpu3FontPercentOverride("", "115"))
        assertEquals("100", EngineSettingsStore.normalizeKrWgpu3FontPercentOverride("55", "invalid"))
        assertEquals("100", EngineSettingsStore.normalizeKrWgpu3FontPercentOverride("100", "115"))
        assertEquals("125", EngineSettingsStore.normalizeKrWgpu3FontPercentOverride("125", "60"))
    }
}
