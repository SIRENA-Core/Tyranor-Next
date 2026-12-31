package com.tyranor.next.ui.settings

import android.content.Context
import com.tyranor.next.core.settings.EasyRpgOverride
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.ImpactoOverride
import com.tyranor.next.core.settings.MkxpOverride
import com.tyranor.next.core.settings.PerGameSettingsStore
import com.tyranor.next.core.settings.RenPy86Override
import com.tyranor.next.core.settings.RenPyOverride
import com.tyranor.next.core.settings.RpgMakerOverride
import com.tyranor.next.core.settings.RuffleOverride
import com.tyranor.next.core.settings.YurisOverride
import org.json.JSONObject

/** 保存和开关回调读取当前草稿。`null` 表示尚未单独设置，按空覆盖处理。 */
internal fun <T : Any> currentPerGameDraft(state: T?, empty: T): T = state ?: empty

/** 单字段覆盖写入。字符串与布尔各自用 [string] / [bool]；`null` 表示删除该键（跟随全局）。 */
internal data class PerGameOverrideWrite(
    val key: String,
    val string: String? = null,
    val bool: Boolean? = null,
    val booleanField: Boolean = false,
)

/** 点击保存时读取最新提交，避免书页弹窗或顶栏按钮握着打开时的旧闭包。 */
internal fun interface PerGameCommitSource {
    fun current(): () -> Unit
}

internal fun perGameBookPageSaveAction(source: PerGameCommitSource): () -> Unit =
    { source.current().invoke() }

internal fun perGameFullscreenSaveAction(source: PerGameCommitSource): () -> Unit =
    { source.current().invoke() }

internal fun rpgMakerOverrideWrites(state: RpgMakerOverride?): List<PerGameOverrideWrite> {
    val draft = currentPerGameDraft(state, RpgMakerOverride())
    return listOf(
        boolWrite(PerGameSettingsStore.F_RPG_USE_RUBY18, draft.useRuby18),
        boolWrite(PerGameSettingsStore.F_RPG_SMOOTH_SCALING, draft.smoothScaling),
        boolWrite(PerGameSettingsStore.F_RPG_VSYNC, draft.vsync),
        boolWrite(PerGameSettingsStore.F_RPG_FRAME_SKIP, draft.frameSkip),
        boolWrite(PerGameSettingsStore.F_RPG_SOLID_FONTS, draft.solidFonts),
        boolWrite(PerGameSettingsStore.F_RPG_PATH_CACHE, draft.pathCache),
        boolWrite(PerGameSettingsStore.F_RPG_PREBUILT_PATH_CACHE, draft.prebuiltPathCache),
        boolWrite(PerGameSettingsStore.F_RPG_FAST_PATH_ENUM, draft.fastPathEnum),
        boolWrite(PerGameSettingsStore.F_RPG_COPY_TEXT, draft.copyText),
        boolWrite(PerGameSettingsStore.F_RPG_CHEATS, draft.cheats),
        boolWrite(PerGameSettingsStore.F_RPG_USE_CJK_FONT, draft.useCJKFont),
        boolWrite(PerGameSettingsStore.F_RPG_ENABLE_POSTLOAD_SCRIPTS, draft.enablePostloadScripts),
        boolWrite(PerGameSettingsStore.F_RPG_DEBUG, draft.debug),
        stringWrite(PerGameSettingsStore.F_RPG_CUSTOM_FONT, draft.customFont),
        stringWrite(PerGameSettingsStore.F_RPG_VERTICAL_SCREEN_ALIGN, draft.verticalScreenAlign),
        stringWrite(PerGameSettingsStore.F_RPG_WINDOW_SIZE, draft.windowSize),
        stringWrite(PerGameSettingsStore.F_RPG_SPEED_UP, draft.speedUp),
        stringWrite(PerGameSettingsStore.F_RPG_FONT_SCALE, draft.fontScale),
    )
}

internal fun mkxpOverrideWrites(state: MkxpOverride?): List<PerGameOverrideWrite> {
    val draft = currentPerGameDraft(state, MkxpOverride())
    return listOf(
        boolWrite(PerGameSettingsStore.F_MKXP_SMOOTH_SCALING, draft.smoothScaling),
        boolWrite(PerGameSettingsStore.F_MKXP_VSYNC, draft.vsync),
        boolWrite(PerGameSettingsStore.F_MKXP_FRAME_SKIP, draft.frameSkip),
        boolWrite(PerGameSettingsStore.F_MKXP_PATH_CACHE, draft.pathCache),
        boolWrite(PerGameSettingsStore.F_MKXP_DEBUG, draft.debug),
        stringWrite(PerGameSettingsStore.F_MKXP_CUSTOM_FONT, draft.customFont),
        stringWrite(PerGameSettingsStore.F_MKXP_WINDOW_SIZE, draft.windowSize),
        stringWrite(PerGameSettingsStore.F_MKXP_FONT_SCALE, draft.fontScale),
    )
}

internal fun ruffleOverrideWrites(state: RuffleOverride?): List<PerGameOverrideWrite> {
    val draft = currentPerGameDraft(state, RuffleOverride())
    return listOf(
        stringWrite(
            PerGameSettingsStore.F_RUFFLE_SCREEN_TIMEOUT,
            draft.screenTimeout?.trim()?.toIntOrNull()
                ?.takeIf { it in EngineSettingsStore.RUFFLE_SCREEN_TIMEOUTS }?.toString(),
        ),
        stringWrite(
            PerGameSettingsStore.F_RUFFLE_BACKEND,
            draft.backend?.takeIf { it in EngineSettingsStore.RUFFLE_BACKENDS },
        ),
        stringWrite(
            PerGameSettingsStore.F_RUFFLE_QUALITY,
            draft.quality?.takeIf { it in EngineSettingsStore.RUFFLE_QUALITIES },
        ),
        stringWrite(
            PerGameSettingsStore.F_RUFFLE_SCALE_MODE,
            draft.scaleMode?.takeIf { it in EngineSettingsStore.RUFFLE_SCALE_MODES },
        ),
        stringWrite(
            PerGameSettingsStore.F_RUFFLE_LETTERBOX,
            draft.letterbox?.takeIf { it in EngineSettingsStore.RUFFLE_LETTERBOXES },
        ),
        stringWrite(
            PerGameSettingsStore.F_RUFFLE_LOAD_BEHAVIOR,
            draft.loadBehavior?.takeIf { it in EngineSettingsStore.RUFFLE_LOAD_BEHAVIORS },
        ),
    )
}

internal fun impactoOverrideWrites(state: ImpactoOverride?): List<PerGameOverrideWrite> {
    val draft = currentPerGameDraft(state, ImpactoOverride())
    return listOf(
        boolWrite(PerGameSettingsStore.F_IMPACTO_SWAP_CONFIRM_CANCEL, draft.swapConfirmCancel),
        boolWrite(PerGameSettingsStore.F_IMPACTO_VSYNC, draft.vsync),
        boolWrite(PerGameSettingsStore.F_IMPACTO_VIDEO_PLAYBACK, draft.videoPlayback),
        stringWrite(
            PerGameSettingsStore.F_IMPACTO_SUBTITLES,
            draft.subtitles?.takeIf { it in EngineSettingsStore.IMPACTO_SUBTITLES },
        ),
        boolWrite(PerGameSettingsStore.F_IMPACTO_CLOSE_BACKLOG_AT_END, draft.closeBacklogAtEnd),
        boolWrite(PerGameSettingsStore.F_IMPACTO_DELUSION_MOUSE, draft.delusionMouse),
        boolWrite(PerGameSettingsStore.F_IMPACTO_DEBUG_MODE, draft.debugMode),
        stringWrite(
            PerGameSettingsStore.F_IMPACTO_LOG_LEVEL,
            draft.logLevel?.takeIf { it in EngineSettingsStore.IMPACTO_LOG_LEVELS },
        ),
    )
}

internal fun easyRpgOverrideWrites(state: EasyRpgOverride?): List<PerGameOverrideWrite> {
    val draft = currentPerGameDraft(state, EasyRpgOverride())
    return listOf(
        stringWrite(
            PerGameSettingsStore.F_EASYRPG_ENCODING,
            draft.encoding?.takeIf { it in EngineSettingsStore.EASYRPG_ENCODINGS },
        ),
        stringWrite(
            PerGameSettingsStore.F_EASYRPG_SCALING,
            draft.scaling?.takeIf { it in EngineSettingsStore.EASYRPG_SCALINGS },
        ),
        stringWrite(
            PerGameSettingsStore.F_EASYRPG_GAME_RESOLUTION,
            draft.gameResolution?.takeIf { it in EngineSettingsStore.EASYRPG_RESOLUTIONS },
        ),
        boolWrite(PerGameSettingsStore.F_EASYRPG_STRETCH, draft.stretch),
        boolWrite(PerGameSettingsStore.F_EASYRPG_VSYNC, draft.vsync),
        stringWrite(
            PerGameSettingsStore.F_EASYRPG_FPS_LIMIT,
            draft.fpsLimit?.trim()?.toIntOrNull()
                ?.takeIf { it in EngineSettingsStore.EASYRPG_FPS_LIMIT_RANGE }?.toString(),
        ),
        boolWrite(PerGameSettingsStore.F_EASYRPG_SHOW_FPS, draft.showFps),
        boolWrite(PerGameSettingsStore.F_EASYRPG_DISABLE_AUDIO, draft.disableAudio),
        stringWrite(
            PerGameSettingsStore.F_EASYRPG_MUSIC_VOLUME,
            draft.musicVolume?.trim()?.toIntOrNull()
                ?.takeIf { it in EngineSettingsStore.EASYRPG_VOLUME_RANGE }?.toString(),
        ),
        stringWrite(
            PerGameSettingsStore.F_EASYRPG_SOUND_VOLUME,
            draft.soundVolume?.trim()?.toIntOrNull()
                ?.takeIf { it in EngineSettingsStore.EASYRPG_VOLUME_RANGE }?.toString(),
        ),
        boolWrite(PerGameSettingsStore.F_EASYRPG_NO_RTP, draft.noRtp),
        stringWrite(
            PerGameSettingsStore.F_EASYRPG_PATCH_MODE,
            draft.patchMode?.takeIf { it in EngineSettingsStore.EASYRPG_PATCH_MODES },
        ),
        boolWrite(PerGameSettingsStore.F_EASYRPG_TEST_PLAY, draft.testPlay),
    )
}

internal fun yurisOverrideWrites(state: YurisOverride?): List<PerGameOverrideWrite> {
    val draft = currentPerGameDraft(state, YurisOverride())
    return listOf(
        stringWrite(
            PerGameSettingsStore.F_YURIS_FPS,
            draft.fps?.trim()?.toIntOrNull()
                ?.takeIf { it in EngineSettingsStore.YURIS_FPS_RANGE }?.toString(),
        ),
        stringWrite(
            PerGameSettingsStore.F_YURIS_BACKEND,
            draft.backend?.takeIf { it in EngineSettingsStore.YURIS_BACKENDS },
        ),
        stringWrite(
            PerGameSettingsStore.F_YURIS_GPU_BACKEND,
            draft.gpuBackend?.takeIf { it in EngineSettingsStore.YURIS_GPU_BACKENDS },
        ),
        stringWrite(
            PerGameSettingsStore.F_YURIS_MOVIE_BACKEND,
            draft.movieBackend?.takeIf { it in EngineSettingsStore.YURIS_MOVIE_BACKENDS },
        ),
        stringWrite(
            PerGameSettingsStore.F_YURIS_SAVE_CODEC,
            draft.saveCodec?.takeIf { it in EngineSettingsStore.YURIS_SAVE_CODECS },
        ),
        stringWrite(
            PerGameSettingsStore.F_YURIS_PATCH,
            draft.patch?.takeIf { it in EngineSettingsStore.YURIS_PATCHES },
        ),
        stringWrite(
            PerGameSettingsStore.F_YURIS_FONT_FILE,
            draft.fontFile?.let { EngineSettingsStore.normalizeYurisPath(it) },
        ),
        boolWrite(PerGameSettingsStore.F_YURIS_SHOW_FPS, draft.showFps),
        boolWrite(PerGameSettingsStore.F_YURIS_SHOW_VERSION, draft.showVersion),
        boolWrite(PerGameSettingsStore.F_YURIS_BILINEAR_SCALE, draft.bilinearScale),
        boolWrite(PerGameSettingsStore.F_YURIS_FONT_FALLBACK, draft.fontFallback),
        boolWrite(PerGameSettingsStore.F_YURIS_FONT_LOCK, draft.fontLock),
        stringWrite(
            PerGameSettingsStore.F_YURIS_COMPAT_MODE,
            draft.compatMode?.takeIf { it in EngineSettingsStore.YURIS_COMPAT_MODES },
        ),
        boolWrite(PerGameSettingsStore.F_YURIS_PREFETCH, draft.prefetch),
        boolWrite(PerGameSettingsStore.F_YURIS_SNAPSHOT_DEFER, draft.snapshotDefer),
        boolWrite(PerGameSettingsStore.F_YURIS_DEBUG_LOG, draft.debugLog),
        boolWrite(PerGameSettingsStore.F_YURIS_MOUSE_MODE, draft.mouseMode),
        boolWrite(PerGameSettingsStore.F_YURIS_AUDIO, draft.audio),
    )
}

internal fun saveRenPyOverrides(context: Context, gameId: String, version: String?, state: RenPyOverride?) {
    PerGameSettingsStore.setRenPyOverrides(
        context,
        gameId,
        version,
        currentPerGameDraft(state, RenPyOverride()),
    )
}

internal fun saveRenPy86Overrides(context: Context, gameId: String, state: RenPy86Override?) {
    PerGameSettingsStore.setRenPy86Overrides(
        context,
        gameId,
        currentPerGameDraft(state, RenPy86Override()),
    )
}

/** krkrwgpu3 字体覆盖保存映射：缩放非法覆盖回退有效全局值/100，null 保持跟随全局；字体保留三态。 */
internal fun wgpu3FontOverrideWrites(
    fontPercent: String?,
    font: String?,
    globalFontPercent: String,
): List<PerGameOverrideWrite> = listOf(
    stringWrite(
        PerGameSettingsStore.F_KR_WGPU3_FONT_PERCENT,
        EngineSettingsStore.normalizeKrWgpu3FontPercentOverride(fontPercent, globalFontPercent),
    ),
    stringWrite(PerGameSettingsStore.F_KR_WGPU3_FONT, font),
)

internal fun saveWgpu3FontOverrides(
    context: Context,
    gameId: String,
    fontPercent: String?,
    font: String?,
    globalFontPercent: String,
) {
    writeOverrideFields(context, gameId, wgpu3FontOverrideWrites(fontPercent, font, globalFontPercent))
}

internal fun saveRpgMakerOverrides(context: Context, gameId: String, state: RpgMakerOverride?) {
    writeOverrideFields(context, gameId, rpgMakerOverrideWrites(state))
}

internal fun saveMkxpOverrides(context: Context, gameId: String, state: MkxpOverride?) {
    writeOverrideFields(context, gameId, mkxpOverrideWrites(state))
}

internal fun saveRuffleOverrides(context: Context, gameId: String, state: RuffleOverride?) {
    writeOverrideFields(context, gameId, ruffleOverrideWrites(state))
}

internal fun saveImpactoOverrides(context: Context, gameId: String, state: ImpactoOverride?) {
    writeOverrideFields(context, gameId, impactoOverrideWrites(state))
}

internal fun saveEasyRpgOverrides(context: Context, gameId: String, state: EasyRpgOverride?) {
    writeOverrideFields(context, gameId, easyRpgOverrideWrites(state))
}

internal fun saveYurisOverrides(context: Context, gameId: String, state: YurisOverride?) {
    PerGameSettingsStore.clearLegacyYurisTranslate(context, gameId)
    writeOverrideFields(context, gameId, yurisOverrideWrites(state))
}

/** 把生产保存映射写进覆盖 blob，语义与 [PerGameSettingsStore.setStr] / [PerGameSettingsStore.setBool] 一致。 */
internal fun applyOverrideWrites(blob: JSONObject, writes: List<PerGameOverrideWrite>) {
    writes.forEach { write ->
        if (write.booleanField) {
            if (write.bool == null) blob.remove(write.key) else blob.put(write.key, write.bool)
        } else {
            val value = write.string?.trim()
            if (value == null) blob.remove(write.key) else blob.put(write.key, value)
        }
    }
}

private fun writeOverrideFields(context: Context, gameId: String, writes: List<PerGameOverrideWrite>) {
    writes.forEach { write ->
        if (write.booleanField) {
            PerGameSettingsStore.setBool(context, gameId, write.key, write.bool)
        } else {
            PerGameSettingsStore.setStr(context, gameId, write.key, write.string)
        }
    }
}

private fun stringWrite(key: String, value: String?) = PerGameOverrideWrite(key = key, string = value)

private fun boolWrite(key: String, value: Boolean?) =
    PerGameOverrideWrite(key = key, bool = value, booleanField = true)
