package com.tyranor.next.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 设置拆分后的偏好键隔离回归：MV/MZ Web 页与 mkxp-z（旧 RGSS）页互不写对方键。 */
class RpgMakerPreferenceIsolationTest {

    @Test
    fun webPreferenceValuesOnlyWriteWebKeys() {
        val draft = EngineSettingsStore.RpgMakerWeb(
            externalNetwork = true,
            scopedSaveDir = false,
            modifierEnabled = false,
            legacyRenderer = true,
            saveInterop = true,
            mvVersion = EngineSettingsStore.RPG_MV_V1,
            mzVersion = EngineSettingsStore.RPG_MZ_V0,
            effekseerMode = EngineSettingsStore.RPG_EFFEKSEER_ON,
            audioStreaming = false,
            steamCompat = true,
        )
        val values = EngineSettingsStore.rpgMakerWebPreferenceValues(draft)
        assertEquals(EngineSettingsStore.RPG_MAKER_WEB_KEYS, values.keys)
        assertEquals(true, values[EngineSettingsStore.KEY_TYRANO_EXTERNAL_NETWORK])
        assertEquals(false, values[EngineSettingsStore.KEY_TYRANO_SCOPED_SAVE_DIR])
        assertEquals(false, values[EngineSettingsStore.KEY_RPG_MAKER_MOD_ENABLED])
        assertEquals(true, values[EngineSettingsStore.KEY_RPG_LEGACY_RENDERER])
        assertEquals(true, values[EngineSettingsStore.KEY_RPG_SAVE_INTEROP])
        assertEquals(EngineSettingsStore.RPG_MV_V1, values[EngineSettingsStore.KEY_RPG_MV_ENGINE_VERSION])
        assertEquals(EngineSettingsStore.RPG_MZ_V0, values[EngineSettingsStore.KEY_RPG_MZ_ENGINE_VERSION])
        assertEquals(EngineSettingsStore.RPG_EFFEKSEER_ON, values[EngineSettingsStore.KEY_RPG_EFFEKSEER_MODE])
        assertEquals(false, values[EngineSettingsStore.KEY_RPG_AUDIO_STREAMING])
        assertEquals(true, values[EngineSettingsStore.KEY_RPG_STEAM_COMPAT])
        // 默认值也保持既有默认，供重置/新用户使用。
        val defaults = EngineSettingsStore.rpgMakerWebPreferenceValues(EngineSettingsStore.RpgMakerWeb())
        assertEquals(false, defaults[EngineSettingsStore.KEY_TYRANO_EXTERNAL_NETWORK])
        assertEquals(true, defaults[EngineSettingsStore.KEY_TYRANO_SCOPED_SAVE_DIR])
        assertEquals(true, defaults[EngineSettingsStore.KEY_RPG_MAKER_MOD_ENABLED])
        assertEquals(EngineSettingsStore.RPG_MV_VERSION_DEFAULT, defaults[EngineSettingsStore.KEY_RPG_MV_ENGINE_VERSION])
        assertEquals(EngineSettingsStore.RPG_MZ_VERSION_DEFAULT, defaults[EngineSettingsStore.KEY_RPG_MZ_ENGINE_VERSION])
    }

    @Test
    fun webPreferenceValuesNormalizeDirtyValues() {
        val values = EngineSettingsStore.rpgMakerWebPreferenceValues(
            EngineSettingsStore.RpgMakerWeb(
                mvVersion = "bogus",
                mzVersion = "bogus",
                effekseerMode = "bogus",
            ),
        )
        assertEquals(EngineSettingsStore.RPG_MV_VERSION_DEFAULT, values[EngineSettingsStore.KEY_RPG_MV_ENGINE_VERSION])
        assertEquals(EngineSettingsStore.RPG_MZ_VERSION_DEFAULT, values[EngineSettingsStore.KEY_RPG_MZ_ENGINE_VERSION])
        assertEquals(EngineSettingsStore.RPG_EFFEKSEER_AUTO, values[EngineSettingsStore.KEY_RPG_EFFEKSEER_MODE])
    }

    @Test
    fun rgssPreferenceValuesOnlyWriteRgssKeys() {
        val draft = EngineSettingsStore.RpgMaker(
            useRuby18 = false,
            debug = true,
            smoothScaling = false,
            vsync = true,
            frameSkip = true,
            solidFonts = true,
            pathCache = true,
            prebuiltPathCache = false,
            fastPathEnum = false,
            copyText = true,
            cheats = false,
            useCJKFont = true,
            enablePostloadScripts = true,
            customFont = "  /tmp/font.ttf  ",
            verticalScreenAlign = "center",
            windowSize = "1280x720",
            speedUp = "2",
            fontScale = "1.00",
        )
        val values = EngineSettingsStore.rpgMakerPreferenceValues(draft)
        assertEquals(EngineSettingsStore.RPG_MAKER_RGSS_KEYS, values.keys)
        assertEquals(false, values[EngineSettingsStore.KEY_RPG_USE_RUBY18])
        assertEquals(true, values[EngineSettingsStore.KEY_RPG_DEBUG])
        assertEquals(false, values[EngineSettingsStore.KEY_RPG_SMOOTH_SCALING])
        assertEquals(true, values[EngineSettingsStore.KEY_RPG_VSYNC])
        assertEquals(true, values[EngineSettingsStore.KEY_RPG_FRAME_SKIP])
        assertEquals(true, values[EngineSettingsStore.KEY_RPG_SOLID_FONTS])
        assertEquals(true, values[EngineSettingsStore.KEY_RPG_PATH_CACHE])
        assertEquals(false, values[EngineSettingsStore.KEY_RPG_PREBUILT_PATH_CACHE])
        assertEquals(false, values[EngineSettingsStore.KEY_RPG_FAST_PATH_ENUM])
        assertEquals(true, values[EngineSettingsStore.KEY_RPG_COPY_TEXT])
        assertEquals(false, values[EngineSettingsStore.KEY_RPG_CHEATS])
        assertEquals(true, values[EngineSettingsStore.KEY_RPG_USE_CJK_FONT])
        assertEquals(true, values[EngineSettingsStore.KEY_RPG_ENABLE_POSTLOAD_SCRIPTS])
        assertEquals("/tmp/font.ttf", values[EngineSettingsStore.KEY_RPG_CUSTOM_FONT])
        assertEquals("center", values[EngineSettingsStore.KEY_RPG_VERTICAL_SCREEN_ALIGN])
        assertEquals("1280x720", values[EngineSettingsStore.KEY_RPG_WINDOW_SIZE])
        assertEquals("2", values[EngineSettingsStore.KEY_RPG_SPEED_UP])
        assertEquals("1.00", values[EngineSettingsStore.KEY_RPG_FONT_SCALE])
        assertEquals(
            EngineSettingsStore.RPG_WINDOW_SIZE_DEFAULT,
            EngineSettingsStore.rpgMakerPreferenceValues(EngineSettingsStore.RpgMaker(windowSize = "bogus"))[EngineSettingsStore.KEY_RPG_WINDOW_SIZE],
        )
    }

    @Test
    fun webAndRgssKeySetsAreDisjoint() {
        assertTrue(EngineSettingsStore.RPG_MAKER_WEB_KEYS.intersect(EngineSettingsStore.RPG_MAKER_RGSS_KEYS).isEmpty())
        // Web 页保留与 Tyrano 共享的既有键，不复制给 RGSS 页。
        assertTrue(EngineSettingsStore.KEY_TYRANO_EXTERNAL_NETWORK in EngineSettingsStore.RPG_MAKER_WEB_KEYS)
        assertTrue(EngineSettingsStore.KEY_TYRANO_SCOPED_SAVE_DIR in EngineSettingsStore.RPG_MAKER_WEB_KEYS)
        assertFalse(EngineSettingsStore.KEY_TYRANO_EXTERNAL_NETWORK in EngineSettingsStore.RPG_MAKER_RGSS_KEYS)
        assertFalse(EngineSettingsStore.KEY_TYRANO_SCOPED_SAVE_DIR in EngineSettingsStore.RPG_MAKER_RGSS_KEYS)
        // RGSS 旧节键不进入 Web 页。
        for (key in listOf(
            EngineSettingsStore.KEY_RPG_USE_RUBY18,
            EngineSettingsStore.KEY_RPG_CUSTOM_FONT,
            EngineSettingsStore.KEY_RPG_CHEATS,
        )) {
            assertTrue(key in EngineSettingsStore.RPG_MAKER_RGSS_KEYS)
            assertFalse(key in EngineSettingsStore.RPG_MAKER_WEB_KEYS)
        }
    }
}
