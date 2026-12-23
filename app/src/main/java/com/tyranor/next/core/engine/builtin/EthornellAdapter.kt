package com.tyranor.next.core.engine.builtin

import android.content.Context
import android.net.Uri
import bridge.PrimaryStorageRoot
import com.core.engine.LaunchContract
import com.core.ethornell.EthornellActivity
import com.core.nativeplugin.NativeRuntimePack
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.graphics.putGraphicsPolicyExtras
import com.tyranor.next.core.settings.GraphicsCapabilities
import com.tyranor.next.core.settings.GraphicsFamily
import com.tyranor.next.core.game.launch.EthornellPrepareError
import com.tyranor.next.core.game.launch.LaunchResult
import com.tyranor.next.core.game.model.EthornellPaths
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.save.EthornellSaveStore
import com.tyranor.next.core.game.scan.EngineScanner
import com.tyranor.next.core.i18n.AppLocaleController
import com.tyranor.next.core.settings.ResolvedEngineSettings
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException

/**
 * Ethornell（BGI）宿主：启动前准备资源根校验、字体与游戏目录存档；
 * 会话门控、任务恢复（restoreEthornell）、独占锁与分发令牌仍由启动编排管理。
 */
internal val ethornellAdapter = FixedHostAdapter(
    EngineType.ETHORNELL,
    BuiltinLaunchPlan(EthornellActivity::class.java, NativeRuntimePack.PACK_ETHORNELL),
    prepareLaunchAction = { context, game, path, settings, _ ->
        prepareEthornellLaunch(context, game, path, settings)
    },
) { context, game, path, settings, intent ->
    intent.putExtra(LaunchContract.PATH, File(path).canonicalPath)
    intent.putExtra(LaunchContract.GAME_PATH, File(path).canonicalPath)
    intent.putExtra(LaunchContract.ROOT_URI, game.uri)
    intent.putExtra(LaunchContract.LAUNCH_MODE, LaunchContract.LAUNCH_MODE_ETHORNELL)
    intent.putExtra(LaunchContract.ETHORNELL_NLS, settings.ethornellNls)
    intent.putExtra(LaunchContract.ETHORNELL_TEXT_HIDPI, settings.ethornellTextHidpi)
    intent.putExtra(LaunchContract.ETHORNELL_FONT_PATH, EthornellPaths.validatedFont(context.filesDir, settings.ethornellFont))
    intent.putExtra(LaunchContract.ETHORNELL_USER_DATA_DIR, EthornellPaths.gameUserDataDir(File(path)).absolutePath)
    intent.putExtra(
        LaunchContract.UI_LANGUAGE_TAG,
        AppLocaleController.wrap(context).resources.configuration.locales[0].toLanguageTag(),
    )
    intent.putGraphicsPolicyExtras(settings.ethornellGraphics, GraphicsCapabilities.forRuntime(GraphicsFamily.ETHORNELL))
    intent
}

/** 解析内容 URI 允许的资源卷根；启动路径词法校验与 Ethornell 存档准备共用。 */
internal fun ethornellStorageRoot(path: String): File? {
    val primaryRoot = PrimaryStorageRoot.get()
    if (path == primaryRoot || path.startsWith("$primaryRoot/")) return File(primaryRoot)
    if (path == "/storage/emulated/0" || path.startsWith("/storage/emulated/0/")) return File("/storage/emulated/0")
    if (!path.startsWith("/storage/")) return null
    val volume = path.removePrefix("/storage/").substringBefore('/')
    if (!Regex("[A-Za-z0-9_-]+").matches(volume)) return null
    return File("/storage/$volume")
}

/** 按资源根→引擎特征→字体→用户数据目录顺序准备；阶段与异常映射保持类型化，取消原样传播。 */
private fun prepareEthornellLaunch(
    context: Context,
    game: ScanGame,
    path: String,
    settings: ResolvedEngineSettings,
): BuiltinPrepareResult {
    fun failed(error: EthornellPrepareError) =
        BuiltinPrepareResult(failure = LaunchResult.Failure.EthornellPrepareFailed(error))
    var stage = EthornellPrepareError.RESOURCE_ROOT
    return try {
        val root = File(path).canonicalFile
        if (Uri.parse(game.uri).scheme == "content") {
            val allowed = ethornellStorageRoot(path)?.canonicalFile
                ?: return failed(EthornellPrepareError.RESOURCE_ROOT)
            if (!root.toPath().startsWith(allowed.toPath())) return failed(EthornellPrepareError.RESOURCE_ROOT)
        }
        if (!root.isDirectory || !root.canRead()) return failed(EthornellPrepareError.RESOURCE_ROOT)
        if (EngineScanner.detectEngine(root).engine != EngineType.ETHORNELL) {
            return failed(EthornellPrepareError.BOOTSTRAP)
        }
        stage = EthornellPrepareError.FONT
        if (EthornellPaths.validatedFont(context.filesDir, settings.ethornellFont) == null) {
            return failed(EthornellPrepareError.FONT)
        }
        stage = EthornellPrepareError.USER_DATA
        EthornellSaveStore(context.filesDir, game.uri, root).recoverForLaunch()
        val dir = EthornellPaths.gameUserDataDir(root)
        EthornellPaths.validateGameUserDataDir(root, dir.absolutePath)
        if ((!dir.isDirectory && !dir.mkdirs()) || !dir.canWrite()) {
            return failed(EthornellPrepareError.USER_DATA)
        }
        BuiltinPrepareResult()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: IOException) {
        failed(stage)
    } catch (_: SecurityException) {
        failed(stage)
    }
}
