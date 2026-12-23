package com.tyranor.next.core.engine.builtin

import android.content.Context
import com.core.cmvs.CmvsActivity
import com.core.engine.LaunchContract
import com.core.nativeplugin.NativeRuntimePack
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.launch.CmvsLaunchFiles
import com.tyranor.next.core.game.launch.CmvsPreflight
import com.tyranor.next.core.game.launch.LaunchResult
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.settings.ResolvedEngineSettings
import java.io.File
import java.util.UUID

/**
 * CMVS（cmvs-rs）宿主：NativeActivity + loader；启动前固定顶层 launch.cfg，禁止旧实例复用。
 * 准备阶段生成本次尝试的令牌供分发后回查失败；令牌通过共享 extras 写入 Intent。
 */
internal val cmvsAdapter = FixedHostAdapter(
    EngineType.CMVS,
    BuiltinLaunchPlan(CmvsActivity::class.java, NativeRuntimePack.PACK_CMVS),
    prepareLaunchAction = { context, game, path, settings, _ ->
        prepareCmvsLaunch(context, game, path, settings)
    },
) { _, game, path, _, intent ->
    intent.putExtra(LaunchContract.PATH, path)
    intent.putExtra(LaunchContract.GAME_PATH, path)
    intent.putExtra(LaunchContract.PROJECT_ROOT, path)
    intent.putExtra(LaunchContract.GAME_DIR, path)
    intent.putExtra(LaunchContract.ROOT_URI, game.uri)
    intent.putExtra(LaunchContract.LAUNCH_TARGET, game.launchTarget)
    intent.putExtra(LaunchContract.LAUNCH_MODE, LaunchContract.LAUNCH_MODE_CMVS)
    intent
}

private fun prepareCmvsLaunch(
    context: Context,
    game: ScanGame,
    path: String,
    settings: ResolvedEngineSettings,
): BuiltinPrepareResult {
    if (CmvsLaunchFiles.isRunning(context)) {
        return BuiltinPrepareResult(failure = LaunchResult.Failure.CmvsAlreadyRunning)
    }
    val font = CmvsLaunchFiles.ensureFont(
        context, settings.cmvsFontOverride, settings.cmvsGlobalFont, settings.cmvsFontFace,
    )
    CmvsPreflight.check(context, game, File(path), font?.path, font?.face ?: 0)?.let {
        return BuiltinPrepareResult(failure = it)
    }
    if (font == null) return BuiltinPrepareResult(failure = LaunchResult.Failure.CmvsFontUnavailable)
    val token = UUID.randomUUID().toString()
    if (!CmvsLaunchFiles.write(context, game, File(path), font.path, font.face, settings.cmvsProfile, token)) {
        return BuiltinPrepareResult(failure = LaunchResult.Failure.CmvsLaunchConfigUnavailable)
    }
    return BuiltinPrepareResult(dispatchToken = token)
}
