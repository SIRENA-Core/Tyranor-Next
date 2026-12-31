package com.tyranor.next.ui.settings

import com.tyranor.next.core.game.storage.GameOverridePartitions
import com.tyranor.next.core.settings.EasyRpgOverride
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.ImpactoOverride
import com.tyranor.next.core.settings.PerGameSettingsStore
import com.tyranor.next.core.settings.RenPy86Override
import com.tyranor.next.core.settings.RenPyOverride
import com.tyranor.next.core.settings.RpgMakerOverride
import com.tyranor.next.core.settings.RuffleOverride
import com.tyranor.next.core.settings.YurisOverride
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 单游戏引擎设置：打开后的空草稿被改过时，生产保存映射必须写入最新覆盖；
 * 分区组装后再解析应回显同一组值。改回跟随全局时对应键被移除。
 */
class PerGameSettingsSaveReloadTest {

    @Test
    fun yurisLatestDraftSurvivesSaveAndReload() {
        var draft: YurisOverride? = null
        val opened = draft
        draft = currentPerGameDraft(draft, YurisOverride()).copy(
            mouseMode = true,
            prefetch = true,
            debugLog = true,
            saveCodec = "zlib",
        )

        val openedBlob = savedBlob(yurisOverrideWrites(opened))
        assertNull(PerGameSettingsStore.toYurisOverride(openedBlob)?.mouseMode)

        val restored = PerGameSettingsStore.toYurisOverride(savedBlob(yurisOverrideWrites(draft)))
        assertEquals(true, restored?.mouseMode)
        assertEquals(true, restored?.prefetch)
        assertEquals(true, restored?.debugLog)
        assertEquals("zlib", restored?.saveCodec)
        assertNull(restored?.audio)
    }

    @Test
    fun yurisFollowGlobalRemovesOverrideKeys() {
        val blob = JSONObject()
        applyOverrideWrites(
            blob,
            yurisOverrideWrites(YurisOverride(mouseMode = true, prefetch = true, saveCodec = "zlib")),
        )
        applyOverrideWrites(
            blob,
            yurisOverrideWrites(YurisOverride(mouseMode = null, prefetch = true, saveCodec = null)),
        )
        val restoredJson = reload(blob)
        assertFalse(restoredJson.has(PerGameSettingsStore.F_YURIS_MOUSE_MODE))
        assertFalse(restoredJson.has(PerGameSettingsStore.F_YURIS_SAVE_CODEC))
        val restored = PerGameSettingsStore.toYurisOverride(restoredJson)
        assertNull(restored?.mouseMode)
        assertNull(restored?.saveCodec)
        assertEquals(true, restored?.prefetch)
    }

    @Test
    fun renpyLatestDraftSurvivesSaveAndReload() {
        var draft: RenPyOverride? = null
        var draft86: RenPy86Override? = null
        var version: String? = null
        draft = currentPerGameDraft(draft, RenPyOverride()).copy(vsync = true, hwVideo = false)
        draft86 = currentPerGameDraft(draft86, RenPy86Override()).copy(gamepad = true, vsync = false)
        version = EngineSettingsStore.RENPY_86

        val blob = JSONObject()
        PerGameSettingsStore.applyRenPyOverrides(blob, version, currentPerGameDraft(draft, RenPyOverride()))
        PerGameSettingsStore.applyRenPy86Overrides(blob, currentPerGameDraft(draft86, RenPy86Override()))
        val restored = reload(blob)
        val renpy = PerGameSettingsStore.toRenPyOverride(restored)
        val renpy86 = PerGameSettingsStore.toRenPy86Override(restored)
        assertEquals(EngineSettingsStore.RENPY_86, PerGameSettingsStore.strFrom(restored, PerGameSettingsStore.F_RENPY_VERSION))
        assertEquals(true, renpy?.vsync)
        assertEquals(false, renpy?.hwVideo)
        assertNull(renpy?.cheats)
        assertEquals(false, renpy86?.vsync)
        assertEquals(true, renpy86?.gamepad)
        assertNull(renpy86?.autosave)
    }

    @Test
    fun renpyFollowGlobalRemovesOverrideKeys() {
        val blob = JSONObject()
        PerGameSettingsStore.applyRenPyOverrides(
            blob,
            EngineSettingsStore.RENPY_86,
            RenPyOverride(vsync = true, hwVideo = false),
        )
        PerGameSettingsStore.applyRenPy86Overrides(blob, RenPy86Override(gamepad = true, vsync = false))
        PerGameSettingsStore.applyRenPyOverrides(blob, null, RenPyOverride(vsync = null, hwVideo = false))
        PerGameSettingsStore.applyRenPy86Overrides(blob, RenPy86Override(gamepad = null, vsync = false))
        val restored = reload(blob)
        assertNull(PerGameSettingsStore.strFrom(restored, PerGameSettingsStore.F_RENPY_VERSION))
        assertNull(PerGameSettingsStore.boolFrom(restored, PerGameSettingsStore.F_RENPY_VSYNC))
        assertNull(PerGameSettingsStore.boolFrom(restored, PerGameSettingsStore.F_RENPY86_GAMEPAD))
        assertEquals(false, PerGameSettingsStore.toRenPyOverride(restored)?.hwVideo)
        assertEquals(false, PerGameSettingsStore.toRenPy86Override(restored)?.vsync)
    }

    @Test
    fun ruffleLatestDraftSurvivesSaveAndReload() {
        var draft: RuffleOverride? = null
        draft = currentPerGameDraft(draft, RuffleOverride()).copy(backend = "vulkan", letterbox = "off")
        val restored = PerGameSettingsStore.toRuffleOverride(savedBlob(ruffleOverrideWrites(draft)))
        assertEquals("vulkan", restored?.backend)
        assertEquals("off", restored?.letterbox)
        assertNull(restored?.quality)
    }

    @Test
    fun ruffleFollowGlobalRemovesOverrideKeys() {
        val blob = JSONObject()
        applyOverrideWrites(blob, ruffleOverrideWrites(RuffleOverride(backend = "vulkan", letterbox = "off")))
        applyOverrideWrites(blob, ruffleOverrideWrites(RuffleOverride(backend = null, letterbox = "off")))
        val restored = reload(blob)
        assertFalse(restored.has(PerGameSettingsStore.F_RUFFLE_BACKEND))
        assertEquals("off", PerGameSettingsStore.toRuffleOverride(restored)?.letterbox)
    }

    @Test
    fun impactoLatestDraftSurvivesSaveAndReload() {
        var draft: ImpactoOverride? = null
        draft = currentPerGameDraft(draft, ImpactoOverride()).copy(
            vsync = true,
            debugMode = false,
            logLevel = EngineSettingsStore.IMPACTO_LOG_LEVEL_WARNING,
        )
        val restored = PerGameSettingsStore.toImpactoOverride(savedBlob(impactoOverrideWrites(draft)))
        assertEquals(true, restored?.vsync)
        assertEquals(false, restored?.debugMode)
        assertEquals(EngineSettingsStore.IMPACTO_LOG_LEVEL_WARNING, restored?.logLevel)
        assertNull(restored?.subtitles)
    }

    @Test
    fun impactoFollowGlobalRemovesOverrideKeys() {
        val blob = JSONObject()
        applyOverrideWrites(
            blob,
            impactoOverrideWrites(
                ImpactoOverride(vsync = true, logLevel = EngineSettingsStore.IMPACTO_LOG_LEVEL_WARNING),
            ),
        )
        applyOverrideWrites(blob, impactoOverrideWrites(ImpactoOverride(vsync = true, logLevel = null)))
        val restored = reload(blob)
        assertFalse(restored.has(PerGameSettingsStore.F_IMPACTO_LOG_LEVEL))
        assertEquals(true, PerGameSettingsStore.toImpactoOverride(restored)?.vsync)
        assertNull(PerGameSettingsStore.toImpactoOverride(restored)?.logLevel)
    }

    @Test
    fun easyRpgLatestDraftSurvivesSaveAndReload() {
        var draft: EasyRpgOverride? = null
        draft = currentPerGameDraft(draft, EasyRpgOverride()).copy(vsync = true, showFps = false, encoding = "65001")
        val restored = PerGameSettingsStore.toEasyRpgOverride(savedBlob(easyRpgOverrideWrites(draft)))
        assertEquals(true, restored?.vsync)
        assertEquals(false, restored?.showFps)
        assertEquals("65001", restored?.encoding)
        assertNull(restored?.stretch)
    }

    @Test
    fun easyRpgFollowGlobalRemovesOverrideKeys() {
        val blob = JSONObject()
        applyOverrideWrites(blob, easyRpgOverrideWrites(EasyRpgOverride(vsync = true, encoding = "65001")))
        applyOverrideWrites(blob, easyRpgOverrideWrites(EasyRpgOverride(vsync = true, encoding = null)))
        val restored = reload(blob)
        assertFalse(restored.has(PerGameSettingsStore.F_EASYRPG_ENCODING))
        assertEquals(true, PerGameSettingsStore.toEasyRpgOverride(restored)?.vsync)
        assertNull(PerGameSettingsStore.toEasyRpgOverride(restored)?.encoding)
    }

    @Test
    fun rpgMakerLatestDraftSurvivesSaveAndReload() {
        var draft: RpgMakerOverride? = null
        draft = currentPerGameDraft(draft, RpgMakerOverride()).copy(vsync = true, debug = false, windowSize = "1280x720")
        val restored = PerGameSettingsStore.toRpgMakerOverride(savedBlob(rpgMakerOverrideWrites(draft)))
        assertEquals(true, restored?.vsync)
        assertEquals(false, restored?.debug)
        assertEquals("1280x720", restored?.windowSize)
        assertNull(restored?.cheats)
    }

    @Test
    fun rpgMakerFollowGlobalRemovesOverrideKeys() {
        val blob = JSONObject()
        applyOverrideWrites(blob, rpgMakerOverrideWrites(RpgMakerOverride(vsync = true, windowSize = "1280x720")))
        applyOverrideWrites(blob, rpgMakerOverrideWrites(RpgMakerOverride(vsync = true, windowSize = null)))
        val restored = reload(blob)
        assertFalse(restored.has(PerGameSettingsStore.F_RPG_WINDOW_SIZE))
        assertEquals(true, PerGameSettingsStore.toRpgMakerOverride(restored)?.vsync)
        assertNull(PerGameSettingsStore.toRpgMakerOverride(restored)?.windowSize)
    }

    @Test
    fun invalidWhitelistValuesAreDroppedByProductionSaveMapping() {
        val easy = savedBlob(easyRpgOverrideWrites(EasyRpgOverride(encoding = "utf8")))
        assertFalse(easy.has(PerGameSettingsStore.F_EASYRPG_ENCODING))
        val impacto = savedBlob(impactoOverrideWrites(ImpactoOverride(logLevel = "warn")))
        assertFalse(impacto.has(PerGameSettingsStore.F_IMPACTO_LOG_LEVEL))
    }

    @Test
    fun bookPageAndFullscreenSaveActionsInvokeLatestCommit() {
        var latest: () -> Unit = { error("unset") }
        val source = PerGameCommitSource { latest }
        val bookPageSave = perGameBookPageSaveAction(source)
        val fullscreenSave = perGameFullscreenSaveAction(source)

        val calls = mutableListOf<String>()
        latest = { calls += "book-stale" }
        latest = { calls += "book-latest" }
        bookPageSave()
        latest = { calls += "fullscreen-latest" }
        fullscreenSave()

        assertEquals(listOf("book-latest", "fullscreen-latest"), calls)
        assertTrue(calls.none { it.endsWith("stale") })
    }

    @Test
    fun wgpu3InvalidScaleOverrideSavesValidGlobalThenDefault() {
        val fallbackGlobal = savedBlob(wgpu3FontOverrideWrites("55", null, "115"))
        assertEquals(
            "115",
            PerGameSettingsStore.strFrom(fallbackGlobal, PerGameSettingsStore.F_KR_WGPU3_FONT_PERCENT),
        )
        val fallbackDefault = savedBlob(wgpu3FontOverrideWrites("55", null, "invalid"))
        assertEquals(
            "100",
            PerGameSettingsStore.strFrom(fallbackDefault, PerGameSettingsStore.F_KR_WGPU3_FONT_PERCENT),
        )
        val follow = savedBlob(wgpu3FontOverrideWrites(null, null, "115"))
        assertNull(PerGameSettingsStore.strFrom(follow, PerGameSettingsStore.F_KR_WGPU3_FONT_PERCENT))
        val explicitOriginal = savedBlob(wgpu3FontOverrideWrites("100", null, "115"))
        assertEquals(
            "100",
            PerGameSettingsStore.strFrom(explicitOriginal, PerGameSettingsStore.F_KR_WGPU3_FONT_PERCENT),
        )
        val explicitScaled = savedBlob(wgpu3FontOverrideWrites("60", null, "115"))
        assertEquals(
            "60",
            PerGameSettingsStore.strFrom(explicitScaled, PerGameSettingsStore.F_KR_WGPU3_FONT_PERCENT),
        )
    }

    @Test
    fun wgpu3FontSaveAndReloadPreserveThreeStates() {
        val follow = savedBlob(wgpu3FontOverrideWrites(null, null, "115"))
        assertFalse(follow.has(PerGameSettingsStore.F_KR_WGPU3_FONT))
        assertNull(PerGameSettingsStore.strFrom(follow, PerGameSettingsStore.F_KR_WGPU3_FONT))

        val builtin = savedBlob(wgpu3FontOverrideWrites("60", "", "115"))
        assertEquals("", PerGameSettingsStore.strFrom(builtin, PerGameSettingsStore.F_KR_WGPU3_FONT))

        val picked = savedBlob(wgpu3FontOverrideWrites("60", "/fonts/game.otf", "115"))
        assertEquals("/fonts/game.otf", PerGameSettingsStore.strFrom(picked, PerGameSettingsStore.F_KR_WGPU3_FONT))
    }

    private fun savedBlob(writes: List<PerGameOverrideWrite>): JSONObject {
        val blob = JSONObject()
        applyOverrideWrites(blob, writes)
        return reload(blob)
    }

    private fun reload(blob: JSONObject): JSONObject =
        GameOverridePartitions.assemble(GameOverridePartitions.split("/games/demo", blob, 1L))
}
