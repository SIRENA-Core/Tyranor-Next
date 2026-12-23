package com.tyranor.next.core.engine.builtin

import com.core.engine.LaunchContract
import com.core.games.FramebufferGameActivity
import com.core.nativeplugin.NativeRuntimePack
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.graphics.putLaunchedGraphicsPolicyExtras
import com.tyranor.next.core.settings.EngineSettingsStore

/** RealLive / AVG32 / UK2：真实路径 + 引擎 id + 文本编码。 */
internal val realliveAdapter: FixedHostAdapter = framebufferAdapter(EngineType.REALLIVE, "reallive")
internal val avg32Adapter: FixedHostAdapter = framebufferAdapter(EngineType.AVG32, "avg32")
internal val uk2Adapter: FixedHostAdapter = framebufferAdapter(EngineType.UK2, "uk2")

private fun framebufferAdapter(engine: EngineType, id: String) = FixedHostAdapter(
    engine,
    BuiltinLaunchPlan(FramebufferGameActivity::class.java, NativeRuntimePack.PACK_SIGLUS, id),
) { _, game, path, settings, intent ->
    // RealLive / AVG32 / UK2 与 Siglus 共用同一 libsiglus.so 运行库并走 CPU 帧缓冲 ABI，
    // 滤镜设置与单游戏覆盖键沿用 Siglus，不另立偏好键。
    intent.putLaunchedGraphicsPolicyExtras(game.engine, settings.siglusGraphics, settings.onsGraphics)
    intent.putExtra(LaunchContract.PATH, path)
    intent.putExtra(LaunchContract.GAME_PATH, path)
    intent.putExtra(LaunchContract.PROJECT_ROOT, path)
    intent.putExtra(LaunchContract.GAME_DIR, path)
    intent.putExtra(LaunchContract.ROOT_URI, game.uri)
    intent.putExtra(LaunchContract.LAUNCH_TARGET, game.launchTarget)
    intent.putExtra(LaunchContract.LAUNCH_MODE, LaunchContract.LAUNCH_MODE_FRAMEBUFFER)
    intent.putExtra(LaunchContract.GAMES_ENGINE, id)
    val nls = settings.fbNls
    if (nls.isNotBlank() && nls != EngineSettingsStore.FB_NLS_AUTO) {
        intent.putExtra(LaunchContract.GAMES_NLS, nls)
    }
    intent
}
