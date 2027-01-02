package com.tyranor.next.ui.settings

import com.tyranor.next.core.settings.EngineSettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 草稿 Saver 的恢复边界：字段缺失/类型不匹配应回退到 prefs，而不是在重建时崩溃。 */
class RpgMakerSettingsSaverTest {

    @Test
    fun webSaverRestoresValidDraft() {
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
        val restored = safeRpgMakerWebRestore(
            listOf(
                draft.externalNetwork,
                draft.scopedSaveDir,
                draft.modifierEnabled,
                draft.legacyRenderer,
                draft.saveInterop,
                draft.mvVersion,
                draft.mzVersion,
                draft.effekseerMode,
                draft.audioStreaming,
                draft.steamCompat,
            ),
        )
        assertEquals(draft, restored)
    }

    @Test
    fun webSaverRejectsWrongShape() {
        assertNull(safeRpgMakerWebRestore(emptyList()))
        assertNull(safeRpgMakerWebRestore(listOf(true, false)))
        assertNull(safeRpgMakerWebRestore(listOf(true, true, true, false, false, "v2", "v2", "auto", true)))
        assertNull(
            safeRpgMakerWebRestore(
                listOf("true", true, true, false, false, "v2", "v2", "auto", true, false),
            ),
        )
    }

    @Test
    fun rgssSaverRestoresValidDraftAndRejectsWrongShape() {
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
            customFont = "/font.ttf",
            verticalScreenAlign = "center",
            windowSize = "1280x720",
            speedUp = "2",
            fontScale = "1.00",
        )
        val restored = safeRpgMakerRgssRestore(
            listOf(
                draft.useRuby18,
                draft.debug,
                draft.smoothScaling,
                draft.vsync,
                draft.frameSkip,
                draft.solidFonts,
                draft.pathCache,
                draft.prebuiltPathCache,
                draft.fastPathEnum,
                draft.copyText,
                draft.cheats,
                draft.useCJKFont,
                draft.enablePostloadScripts,
                draft.customFont,
                draft.verticalScreenAlign,
                draft.windowSize,
                draft.speedUp,
                draft.fontScale,
            ),
        )
        assertEquals(draft, restored)
        assertNull(safeRpgMakerRgssRestore(emptyList()))
        assertNull(safeRpgMakerRgssRestore(listOf(true, false)))
        assertNull(
            safeRpgMakerRgssRestore(
                listOf(true, false, true, false, false, false, false, true, true, false, true, false, false, 42, "top-center", "640x480", "1", "0.75"),
            ),
        )
    }

    @Test
    fun mkxpSaverRestoresValidDraftAndRejectsWrongShape() {
        val draft = EngineSettingsStore.Mkxp(
            smoothScaling = false,
            vsync = true,
            frameSkip = true,
            pathCache = true,
            debug = true,
            customFont = "/sdcard/JoiPlay/fonts/demo.ttf",
            windowSize = "1280x720",
            fontScale = "1.00",
        )
        assertEquals(
            draft,
            safeMkxpRestore(
                listOf(
                    draft.smoothScaling,
                    draft.vsync,
                    draft.frameSkip,
                    draft.pathCache,
                    draft.debug,
                    draft.customFont,
                    draft.windowSize,
                    draft.fontScale,
                ),
            ),
        )
        assertNull(safeMkxpRestore(emptyList()))
        assertNull(safeMkxpRestore(listOf(true, false)))
        assertNull(
            safeMkxpRestore(
                listOf(false, true, true, true, true, 42, "1280x720", "1.00"),
            ),
        )
    }
}
