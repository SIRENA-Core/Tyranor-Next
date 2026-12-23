package com.tyranor.next.core.engine.builtin

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.core.engine.LaunchContract
import com.core.nativeplugin.NativeRuntimePack
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.graphics.putLaunchedGraphicsPolicyExtras
import com.tyranor.next.core.game.launch.EngineLauncher
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.ResolvedEngineSettings
import com.yuri.onscripter.ONScripter
import java.io.File

private const val TAG = "EngineLauncher" // 沿用旧内联分支日志标签

/** 参数构造和分发前建目录复用本次尝试的存档目录，避免外部存储可用性变化导致两者不一致。 */
internal val onsAdapter: BuiltinEngineAdapter = object : BuiltinEngineAdapter(
    EngineType.ONS,
    BuiltinLaunchPlan(ONScripter::class.java, NativeRuntimePack.PACK_IJK, packOptional = true),
) {
    override fun buildIntent(context: Context, path: String, game: ScanGame, settings: ResolvedEngineSettings): Intent =
        requireNotNull(buildRequest(context, game, path, settings).intent)

    override suspend fun buildDispatchIntent(
        context: Context,
        game: ScanGame,
        path: String,
        settings: ResolvedEngineSettings,
        patchChoice: EngineLauncher.ArtemisPatchChoice?,
        prepared: BuiltinPrepareResult,
    ): BuiltinDispatchIntent = buildRequest(context, game, path, settings)

    private fun buildRequest(
        context: Context,
        game: ScanGame,
        path: String,
        settings: ResolvedEngineSettings,
    ): BuiltinDispatchIntent {
        val launch = OnsLaunch(path, settings.ons) { context.getExternalFilesDir(null) ?: context.filesDir }
        val intent = Intent(context, resolve().activity)
        intent.putStringArrayListExtra(LaunchContract.GAME_ARGS, launch.args())
        intent.putExtra(LaunchContract.GAME_URI, Uri.fromFile(File(path)).toString())
        intent.putExtra(LaunchContract.PATH, path)
        intent.putExtra(LaunchContract.GAME_PATH, path)
        intent.putExtra(LaunchContract.ROOT_URI, game.uri)
        intent.putExtra(LaunchContract.LAUNCH_TARGET, game.launchTarget)
        intent.putExtra(LaunchContract.LAUNCH_MODE, LaunchContract.LAUNCH_MODE_ONS)
        intent.putExtra(LaunchContract.IGNORE_CUTOUT, launch.ignoreCutout)
        intent.putLaunchedGraphicsPolicyExtras(game.engine, settings.siglusGraphics, settings.onsGraphics)
        return BuiltinDispatchIntent(intent = intent, afterPresentation = { caller ->
            val ready = launch.ensureSaveDir { EngineLauncher.createSafDirectoryForStoragePath(caller, it) }
            if (!ready) {
                Log.w(TAG, "ONS save dir not created before launch, still passing --save-dir")
            }
            Log.i(TAG, "ONS launch scopedSaveDir=${launch.scopedSaveDir} ready=$ready")
        })
    }
}

/** 保留本次设置快照和已解析的目录，不保留 Context 或目录提供者。非独立存档仍允许 SAF 建目录。 */
internal class OnsLaunch(
    private val path: String,
    settings: EngineSettingsStore.Ons,
    scopedRoot: () -> File,
) {
    private val ons = settings.copy()
    val scopedSaveDir: Boolean get() = ons.scopedSaveDir
    val ignoreCutout: Boolean get() = ons.ignoreCutout

    private val saveDir = if (scopedSaveDir) {
        File(File(scopedRoot(), "save"), File(path).name)
    } else {
        File(path, "save")
    }

    fun args(): ArrayList<String> = buildOnsArgs(path, ons, saveDir)

    fun ensureSaveDir(createViaSaf: (String) -> Boolean): Boolean =
        saveDir.isDirectory || saveDir.mkdirs() || (!ons.scopedSaveDir && createViaSaf(saveDir.absolutePath))
}

/** 纯参数构造：顺序与旧内联 ONS 分支逐项一致，不触碰文件系统。 */
internal fun buildOnsArgs(
    path: String,
    ons: EngineSettingsStore.Ons,
    saveDir: File,
): ArrayList<String> {
    val args = ArrayList<String>()
    args.add("--root")
    args.add(path)
    args.add("--font")
    args.add(if (path.endsWith("/")) "${path}default.ttf" else "$path/default.ttf")
    args.add(if (ons.stretchFull) "--fullscreen2" else "--fullscreen")
    if (ons.disableVideo) args.add("--no-video")
    args.add("--enc:" + EngineSettingsStore.normalizeEncoding(ons.encoding))
    args.add("--save-dir")
    args.add(saveDir.absolutePath)
    if (ons.sharpness) {
        args.add("--sharpness")
        args.add(safeSharpnessValue(ons.sharpnessValue))
    }
    return args
}

/** 与 OnsSettings.safeSharpness 一致：只接受 0.1~10.0 的数字，否则回退 "2"。 */
internal fun safeSharpnessValue(value: String): String {
    val v = value.trim()
    if (v.isEmpty()) return "2"
    val parsed = v.toDoubleOrNull() ?: return "2"
    if (parsed.isNaN() || parsed.isInfinite()) return "2"
    if (parsed < 0.1 || parsed > 10.0) return "2"
    return v
}
