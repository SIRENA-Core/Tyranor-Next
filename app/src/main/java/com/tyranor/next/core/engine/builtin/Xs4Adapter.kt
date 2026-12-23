package com.tyranor.next.core.engine.builtin

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.util.Log
import com.core.engine.LaunchContract
import com.core.nativeplugin.NativeRuntimePack
import com.core.xsys4.Xs4Activity
import com.core.xsys4.Xs4Entry
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.launch.LaunchResult
import com.tyranor.next.core.game.launch.Xs4Preflight
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.model.Xs4Paths
import com.tyranor.next.core.game.save.GameSaveException
import com.tyranor.next.core.game.save.GameSaveManager
import com.tyranor.next.core.game.save.sync.SAVE_DIRECTORY_KEY_PREFIX
import com.tyranor.next.core.settings.ResolvedEngineSettings
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** 沿用旧启动器日志标签，旧壳存档迁移失败可重试。 */
private const val TAG = "EngineLauncher"

/**
 * System4（xsystem4）宿主：启动前预检（入口 ini 与 GLES 3.0）、存档目录预创建与旧壳存档导入，
 * 以及路径/编码/字体/手柄/advanced 参数下发；AIN 审计沿用同一套选项写入。
 */
internal val xs4Adapter = FixedHostAdapter(
    EngineType.XSYS4,
    BuiltinLaunchPlan(Xs4Activity::class.java, NativeRuntimePack.PACK_XSYSTEM),
    prepareLaunchAction = { context, game, path, settings, request ->
        BuiltinPrepareResult(prepareXs4Launch(context, game, path, settings, request))
    },
    write = { context, game, path, settings, intent ->
        val saveDir = resolveXs4SaveDir(context, path, game.launchFile, settings)
            ?: throw IllegalStateException("xs4 scoped save dir unavailable after ensure")
        intent.putXs4LaunchOptions(path, game, settings)
        intent.putExtra(LaunchContract.ROOT_URI, game.uri)
        intent.putExtra(LaunchContract.LAUNCH_MODE, LaunchContract.LAUNCH_MODE_XSYS4)
        intent.putExtra(LaunchContract.XS4_SAVE_DIR, saveDir.absolutePath)
        intent.putExtra(LaunchContract.XS4_SCOPED_SAVE_DIR, settings.xs4ScopedSaveDir)
        intent
    },
)

/**
 * System4 启动前置准备，保持原启动器顺序与失败类型：
 * 入口 ini/GLES 预检 → 解析生效存档目录 → 预创建 → 满足资格时导入旧壳存档。
 */
private suspend fun prepareXs4Launch(
    context: Context,
    game: ScanGame,
    path: String,
    settings: ResolvedEngineSettings,
    request: BuiltinPrepareRequest,
): LaunchResult.Failure? {
    preflightXs4(context, path, game.launchFile)?.let { return it }
    val saveDir = resolveXs4SaveDir(context, path, game.launchFile, settings)
        ?: return LaunchResult.Failure.Xs4SaveDirUnavailable(null)
    ensureXs4SaveDir(saveDir)?.let { return it }
    if (isXs4LegacyImportEligible(request.allowLegacySaveImport, request.expectedSaveDirectoryKey, saveDir)) {
        try {
            val caller = currentCoroutineContext()
            GameSaveManager(context).importLegacyXs4SavesOnLaunch(game, File(path), saveDir, caller::ensureActive)
        } catch (failure: GameSaveException) {
            Log.w(TAG, "System4 legacy save migration can be retried in save management", failure)
        }
    }
    return null
}

/** 旧壳存档导入资格：仅受管启动、准入键等于生效存档目录标识时允许。 */
internal fun isXs4LegacyImportEligible(
    allowLegacySaveImport: Boolean,
    expectedSaveDirectoryKey: String?,
    saveDir: File,
): Boolean = allowLegacySaveImport &&
    expectedSaveDirectoryKey == SAVE_DIRECTORY_KEY_PREFIX + saveDir.canonicalPath

internal fun Intent.putXs4LaunchOptions(path: String, game: ScanGame, settings: ResolvedEngineSettings) {
    putExtra(LaunchContract.PATH, path)
    putExtra(LaunchContract.GAME_PATH, path)
    putExtra(LaunchContract.PROJECT_ROOT, path)
    putExtra(LaunchContract.GAME_DIR, path)
    putExtra(LaunchContract.LAUNCH_TARGET, game.launchTarget)
    game.launchFile?.let { putExtra(LaunchContract.XS4_ENTRY, it) }
    putExtra(LaunchContract.XS4_ENCODING, settings.xs4Encoding)
    putExtra(LaunchContract.XS4_FONT_GOTHIC_PATH, settings.xs4FontGothicPath)
    putExtra(LaunchContract.XS4_FONT_MINCHO_PATH, settings.xs4FontMinchoPath)
    putExtra(LaunchContract.XS4_JOYPAD, settings.xs4Joypad)
    val advanced = settings.xs4Advanced
    advanced.gothicIndex?.let { putExtra(LaunchContract.XS4_GOTHIC_INDEX, it) }
    advanced.minchoIndex?.let { putExtra(LaunchContract.XS4_MINCHO_INDEX, it) }
    advanced.fnlPath?.let { putExtra(LaunchContract.XS4_FNL_PATH, it) }
    advanced.fontScale?.let { putExtra(LaunchContract.XS4_FONT_SCALE, it) }
    advanced.proportional?.let { putExtra(LaunchContract.XS4_PROPORTIONAL, it) }
    advanced.saveFormat?.let { putExtra(LaunchContract.XS4_SAVE_FORMAT, it) }
    putExtra(LaunchContract.XS4_ECHO_MESSAGE, advanced.echoMessage)
    val delay = advanced.messageDelay ?: settings.xs4MsgskipDelay.takeIf { it > 0 }
    delay?.let { putExtra(LaunchContract.XS4_MSGSKIP_DELAY, it) }
}

private fun resolveXs4SaveDir(
    context: Context,
    path: String,
    launchFile: String?,
    settings: ResolvedEngineSettings,
): File? {
    if (settings.xs4ScopedSaveDir) {
        val external = context.getExternalFilesDir(null) ?: return null
        return Xs4Paths.scopedSaveDir(external, path)
    }
    return Xs4Paths.gameDirSaveDir(File(path), launchFile)
}

private fun preflightXs4(context: Context, path: String, launchFile: String?): LaunchResult.Failure? {
    val reqGlEsVersion = context.getSystemService(ActivityManager::class.java)
        ?.deviceConfigurationInfo?.reqGlEsVersion
    return Xs4Preflight.check(
        iniFound = Xs4Entry.resolve(File(path), launchFile) != null,
        reqGlEsVersion = reqGlEsVersion,
    )
}

private fun ensureXs4SaveDir(saveDir: File): LaunchResult.Failure? {
    if (saveDir.isDirectory) return null
    if (saveDir.exists()) return LaunchResult.Failure.Xs4SavePathNotDirectory(saveDir.absolutePath)
    if (saveDir.mkdirs() || saveDir.isDirectory) return null
    return LaunchResult.Failure.Xs4SaveDirUnavailable(saveDir.absolutePath)
}
