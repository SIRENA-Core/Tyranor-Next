package com.tyranor.next.core.engine.builtin

import android.content.Context
import com.core.engine.EnginePrefs
import com.core.engine.LaunchContract
import com.core.nativeplugin.NativeRuntimePack
import com.core.xsys35.Xs35Activity
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.launch.LaunchResult
import com.tyranor.next.core.game.model.Xs35Paths
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.ResolvedEngineSettings
import java.io.File

/**
 * System35（xsystem35）宿主：`-gamedir` 指向含场景档的实际游戏目录（普通形态 = 游戏根，
 * `GAMEDATA/` 形态 = 该子目录），存档目录按「独立存档」生效值解析（与存档镜像同源，
 * 见 [Xs35Paths.scopedSaveDir] / [Xs35Paths.gameDirSaveDir]）。
 * 标题回写登记复用 Siglus 协议：宿主写 `xsys35_title.<pathHash>`，库加载时条件导入，
 * 回写登记在真正分发前完成。
 */
internal val xs35Adapter = FixedHostAdapter(
    EngineType.XSYS35,
    BuiltinLaunchPlan(Xs35Activity::class.java, NativeRuntimePack.PACK_XSYSTEM),
    beforeDispatchAction = { context, game, path, _ ->
        // 标题回写登记：宿主按同一 hash 写标题，app 侧导入时需要 uri 与目录名（判断是否用户改过名）
        val pathHash = Integer.toHexString(path.hashCode())
        context.applicationContext
            .getSharedPreferences(EnginePrefs.APP_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(EnginePrefs.KEY_XSYS35_URI_PREFIX + pathHash, game.uri)
            .putString(EnginePrefs.KEY_XSYS35_DEFAULT_TITLE_PREFIX + pathHash, File(path).name)
            .apply()
    },
    prepareLaunchAction = { context, _, path, settings, _ ->
        BuiltinPrepareResult(ensureXs35SaveDir(context, path, settings))
    },
    write = { context, game, path, settings, intent ->
        val effectiveDir = Xs35Paths.effectiveGameDir(File(path))
        // 上游 prepareLaunch 已保证独立存档开启时外部存储可用；此处不可达，由分发层统一收口为 StartFailed。
        val saveDir = resolveXs35SaveDir(context, path, settings)
            ?: throw IllegalStateException("xs35 scoped save dir unavailable after ensure")
        val pathHash = Integer.toHexString(path.hashCode())
        intent.putExtra(LaunchContract.PATH, effectiveDir.absolutePath)
        intent.putExtra(LaunchContract.GAME_PATH, effectiveDir.absolutePath)
        intent.putExtra(LaunchContract.PROJECT_ROOT, effectiveDir.absolutePath)
        intent.putExtra(LaunchContract.GAME_DIR, effectiveDir.absolutePath)
        intent.putExtra(LaunchContract.ROOT_URI, game.uri)
        intent.putExtra(LaunchContract.LAUNCH_TARGET, game.launchTarget)
        intent.putExtra(LaunchContract.LAUNCH_MODE, LaunchContract.LAUNCH_MODE_XSYS35)
        intent.putExtra(LaunchContract.XS35_PATH_HASH, pathHash)
        intent.putExtra(LaunchContract.XS35_SAVE_DIR, saveDir.absolutePath)
        intent.putExtra(LaunchContract.XS35_SCOPED_SAVE_DIR, settings.xs35ScopedSaveDir)
        if (settings.xs35Renderer != EngineSettingsStore.XSYS35_RENDERER_AUTO) {
            intent.putExtra(LaunchContract.XS35_RENDERER, settings.xs35Renderer)
        }
        intent.putExtra(LaunchContract.XS35_INTEGER_SCALE, settings.xs35IntegerScale)
        intent.putExtra(LaunchContract.XS35_MUTE_UNFOCUS, settings.xs35MuteUnfocus)
        intent
    },
)

/**
 * System35 生效存档目录（与 [ensureXs35SaveDir]、`GameSaveManager.resolveSaveLocation` 同源，
 * 推导只在 [Xs35Paths]）：独立存档开 = 外部存档目录，外部存储不可用返回 null（调用方按
 * 类型化失败处理，绝不回退游戏根）；关闭 = `<生效游戏目录>/save`。
 */
private fun resolveXs35SaveDir(context: Context, path: String, settings: ResolvedEngineSettings): File? {
    if (settings.xs35ScopedSaveDir) {
        val external = context.getExternalFilesDir(null) ?: return null
        return Xs35Paths.scopedSaveDir(external, path)
    }
    return Xs35Paths.gameDirSaveDir(Xs35Paths.effectiveGameDir(File(path)))
}

/**
 * System35 存档目录预创建（仿 `ensureKrSaveDir`，**不回退游戏根**）：
 * 独立存档开（默认）= 应用外部存档目录，外部存储不可用即类型化失败（path = null）；
 * 关闭 = `<生效游戏目录>/save`（`GAMEDATA/` 形态即该子目录内）。
 */
private fun ensureXs35SaveDir(
    context: Context,
    path: String,
    settings: ResolvedEngineSettings,
): LaunchResult.Failure? {
    val saveDir = resolveXs35SaveDir(context, path, settings)
        ?: return LaunchResult.Failure.Xs35SaveDirUnavailable(path = null)
    if (saveDir.isDirectory) return null
    if (saveDir.exists()) return LaunchResult.Failure.Xs35SavePathNotDirectory(saveDir.absolutePath)
    if (saveDir.mkdirs() || saveDir.isDirectory) return null
    return LaunchResult.Failure.Xs35SaveDirUnavailable(saveDir.absolutePath)
}
