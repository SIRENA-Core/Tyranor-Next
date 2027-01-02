package com.tyranor.next.core.engine.mkxp

import com.tyranor.next.core.settings.EngineSettingsStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MkxpManagedConfigTest {
    private val allowedKeys = setOf(
        "smoothScaling", "smoothScalingDown", "bitmapSmoothScaling", "bitmapSmoothScalingDown",
        "vsync", "frameSkip", "pathCache", "debugMode", "fontScale", "defScreenW", "defScreenH",
    )

    @Test
    fun defaultSettingsMapOnlyVerifiedNativeKeys() {
        val json = MkxpManagedConfig.toJson(EngineSettingsStore.RpgMaker())
        assertEquals(1, json.getInt("smoothScaling"))
        assertEquals(1, json.getInt("smoothScalingDown"))
        assertEquals(1, json.getInt("bitmapSmoothScaling"))
        assertEquals(1, json.getInt("bitmapSmoothScalingDown"))
        assertFalse(json.getBoolean("vsync"))
        assertFalse(json.getBoolean("frameSkip"))
        assertTrue(json.getBoolean("pathCache"))
        assertFalse(json.getBoolean("debugMode"))
        assertEquals(0.75, json.getDouble("fontScale"), 0.0001)
        assertFalse(json.has("defScreenW"))
        assertFalse(json.has("defScreenH"))
        for (key in json.keys()) assertTrue("unexpected key $key", key in allowedKeys)
        for (key in listOf("useRuby18", "cheats", "copyText", "solidFonts", "customFont",
            "verticalScreenAlign", "windowSize", "speedUp", "useCJKFont",
            "enablePostloadScripts", "prebuiltPathCache", "fastPathEnum")) {
            assertFalse(key, json.has(key))
        }
    }

    @Test
    fun defaultAutoResolutionUsesDeviceDisplayAndClampsToNativeLimit() {
        val json = MkxpManagedConfig.toJson(
            EngineSettingsStore.Mkxp(),
            deviceDisplay = 2560 to 1600,
        )
        assertEquals(2560, json.getInt("defScreenW"))
        assertEquals(1600, json.getInt("defScreenH"))
        // Without a device hint (legacy callers), auto falls back to no defScreen keys.
        val noDisplay = MkxpManagedConfig.toJson(EngineSettingsStore.Mkxp())
        assertFalse(noDisplay.has("defScreenW"))
        assertFalse(noDisplay.has("defScreenH"))
        // Very large displays are scaled down preserving aspect ratio to fit 4096.
        val large = MkxpManagedConfig.resolveAutoScreenSize(5120 to 2880)
        assertEquals(4096 to 2304, large)
        assertEquals(null, MkxpManagedConfig.resolveAutoScreenSize(0 to 100))
    }

    @Test
    fun customValuesMapToNativeFields() {
        val settings = EngineSettingsStore.RpgMaker(
            debug = true,
            smoothScaling = false,
            vsync = true,
            frameSkip = true,
            pathCache = true,
            windowSize = "800x600",
            fontScale = "1.50",
        )
        val json = JSONObject(MkxpManagedConfig.from(settings))
        assertEquals(0, json.getInt("smoothScaling"))
        assertEquals(0, json.getInt("bitmapSmoothScalingDown"))
        assertTrue(json.getBoolean("vsync"))
        assertTrue(json.getBoolean("frameSkip"))
        assertTrue(json.getBoolean("pathCache"))
        assertTrue(json.getBoolean("debugMode"))
        assertEquals(800, json.getInt("defScreenW"))
        assertEquals(600, json.getInt("defScreenH"))
        assertEquals(1.5, json.getDouble("fontScale"), 0.0001)
        for (key in json.keys()) assertTrue("unexpected key $key", key in allowedKeys)
    }

    @Test
    fun invalidNumericValuesAreOmittedInsteadOfPassedAsInvalidConfig() {
        val settings = EngineSettingsStore.RpgMaker(
            windowSize = "not-a-size",
            fontScale = "9.0",
        )
        val json = MkxpManagedConfig.toJson(settings)
        assertFalse(json.has("defScreenW"))
        assertFalse(json.has("defScreenH"))
        assertFalse(json.has("fontScale"))
    }
}
