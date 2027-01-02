package com.tyranor.next.core.engine.builtin

import android.content.Context
import android.content.Intent
import com.core.engine.EngineSessionRegistry
import com.core.engine.LaunchContract
import com.core.mkxp.MkxpActivity
import com.core.nativeplugin.NativeRuntimePack
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.mkxp.MkxpLaunchPreparation
import com.tyranor.next.core.engine.mkxp.MkxpPreparedLaunch
import com.tyranor.next.core.engine.mkxp.MkxpPrepareResult
import com.tyranor.next.core.game.launch.EngineLauncher
import com.tyranor.next.core.game.launch.LaunchResult
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.settings.ResolvedEngineSettings
import java.io.File

/**
 * mkxp-z（RGSS1/2/3）内置宿主：`MkxpActivity` + `:mkxp` 进程。
 * 准备阶段检查同宿主会话占用并准备覆盖层/运行数据/RTP/字体/受管配置；
 * 运行库包（mkxp 三库）、共享 extras、计时与分发由 `BuiltinLaunchCoordinator` 统一执行。
 * 旧枚举 `RPGMAKER` 经解码映射为 `MKXP_Z`，同样只走该内置宿主，失败不回退外置模块。
 */
internal val mkxpAdapter: BuiltinEngineAdapter = object : BuiltinEngineAdapter(
    EngineType.MKXP_Z,
    BuiltinLaunchPlan(MkxpActivity::class.java, NativeRuntimePack.PACK_MKXP),
) {
    override suspend fun prepareLaunch(
        context: Context,
        game: ScanGame,
        path: String,
        settings: ResolvedEngineSettings,
        request: BuiltinPrepareRequest,
    ): BuiltinPrepareResult = prepareMkxpLaunch(context, game, path, settings)

    override suspend fun buildDispatchIntent(
        context: Context,
        game: ScanGame,
        path: String,
        settings: ResolvedEngineSettings,
        patchChoice: EngineLauncher.ArtemisPatchChoice?,
        prepared: BuiltinPrepareResult,
    ): BuiltinDispatchIntent {
        val launch = prepared.mkxpPrepared
            ?: return BuiltinDispatchIntent(
                failure = LaunchResult.Failure.MkxpPrepareFailed(
                    com.tyranor.next.core.engine.mkxp.MkxpPrepareFailure.LAUNCH_SPEC_INVALID,
                ),
            )
        return buildMkxpDispatchIntent(context, game, launch)
    }

    override fun buildIntent(
        context: Context,
        path: String,
        game: ScanGame,
        settings: ResolvedEngineSettings,
    ): Intent = error("mkxp-z builds its dispatch intent from the launch preparation result")
}

/**
 * 构建本次 mkxp-z 启动 Intent：参数只来自本次准备结果，不缓存到适配器字段。
 * `beforeStart` 在共享 extras 与展示参数附加之后恢复已校验的窗口标题
 * （`applyPlayerPresentation` 会写入原始 `game.title`，宿主会拒绝控制字符或超长标题）。
 */
internal fun buildMkxpDispatchIntent(
    context: Context,
    game: ScanGame,
    launch: MkxpPreparedLaunch,
): BuiltinDispatchIntent {
    val intent = Intent(context, MkxpActivity::class.java).apply {
        putExtra(LaunchContract.LAUNCH_MODE, LaunchContract.MKXP_LAUNCH_MODE)
        putExtra(LaunchContract.PATH, launch.gameRoot.absolutePath)
        putExtra(LaunchContract.GAME_PATH, launch.gameRoot.absolutePath)
        putExtra(LaunchContract.ROOT_URI, game.uri)
        putExtra(LaunchContract.LAUNCH_TARGET, game.launchTarget)
        putExtra(LaunchContract.MKXP_RGSS_MODE, launch.rgssMode)
        putExtra(LaunchContract.MKXP_OVERLAY_ROOT, launch.overlayRoot.absolutePath)
        putExtra(LaunchContract.MKXP_RUNTIME_ROOT, launch.runtimeRoot.absolutePath)
        putExtra(LaunchContract.MKXP_RTP_ROOTS, launch.rtpRoots.map { it.absolutePath }.toTypedArray())
        putExtra(LaunchContract.MKXP_FONT_ROOTS, launch.fontRoots.map { it.absolutePath }.toTypedArray())
        putExtra(LaunchContract.MKXP_PRELOAD_SCRIPTS, launch.preloadScripts.map { it.absolutePath }.toTypedArray())
        putExtra(LaunchContract.MKXP_RUBY_LOADPATHS, launch.rubyLoadpaths.map { it.absolutePath }.toTypedArray())
        putExtra(LaunchContract.MKXP_MANAGED_CONFIG, launch.managedConfigJson)
        putExtra(LaunchContract.MKXP_KERNEL_SHA256, launch.mainLibrarySha256)
        putExtra(LaunchContract.GAMES_TITLE, launch.windowTitle)
    }
    return BuiltinDispatchIntent(
        intent = intent,
        beforeStart = { _, dispatched ->
            dispatched.putExtra(LaunchContract.GAMES_TITLE, launch.windowTitle)
        },
    )
}

/**
 * mkxp-z 启动前置准备：检查同宿主会话占用，再准备覆盖层、运行数据、RTP、字体与受管配置。
 * 失败返回类型化原因，取消原样传播。
 */
internal suspend fun prepareMkxpLaunch(
    context: Context,
    game: ScanGame,
    path: String,
    settings: ResolvedEngineSettings,
): BuiltinPrepareResult {
    val live = EngineSessionRegistry.currentLiveGame(context, EngineSessionRegistry.HOST_MKXP)
    if (live != null && !sameMkxpPath(live, path)) {
        return BuiltinPrepareResult(failure = LaunchResult.Failure.MkxpAlreadyRunning)
    }
    val hint = EngineLauncher.mkxpMetadataHint(game)
    // 单游戏设置页按 overlayGameKey(game.uri, path) 导入旧档；启动必须挂载同一个覆盖层根。
    val gameKey = MkxpLaunchPreparation.overlayGameKey(game.uri, path)
    val prepared = MkxpLaunchPreparation.prepare(
        context = context.applicationContext,
        gameDir = File(path),
        gameKey = gameKey,
        title = game.title,
        metadataHint = hint,
        settings = settings.mkxp,
    )
    return when (prepared) {
        is MkxpPrepareResult.Failure -> BuiltinPrepareResult(
            failure = LaunchResult.Failure.MkxpPrepareFailed(prepared.reason, prepared.validationCode),
        )
        is MkxpPrepareResult.Ready -> BuiltinPrepareResult(mkxpPrepared = prepared.prepared)
    }
}

internal fun sameMkxpPath(a: String, b: String): Boolean = try {
    File(a).canonicalPath == File(b).canonicalPath
} catch (_: Throwable) {
    a == b
}
