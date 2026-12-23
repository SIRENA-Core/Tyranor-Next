package com.tyranor.next.core.engine.builtin

import android.content.Context
import android.content.Intent
import com.core.engine.LaunchContract
import com.core.nativeplugin.NativeRuntimePack
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.storage.SystemNnnGameDirectory
import com.tyranor.next.core.settings.ResolvedEngineSettings
import com.tyranor.runtime.systemnnn.PlayerActivity
import com.tyranor.runtime.systemnnn.SystemNnnHost
import java.io.File

internal val systemNnnAdapter = SystemNnnAdapter()

/**
 * SystemNNN（Emberfall）宿主：Intent 由 [SystemNnnHost.createLaunchIntent] 构建，仅追加原目录身份；
 * 存活任务恢复、资源目录准备、存档锁与重试仍由启动编排管理。
 */
internal class SystemNnnAdapter : BuiltinEngineAdapter(
    EngineType.SYSTEMNNN,
    BuiltinLaunchPlan(PlayerActivity::class.java, NativeRuntimePack.PACK_SYSTEMNNN),
) {
    override fun buildIntent(
        context: Context,
        path: String,
        game: ScanGame,
        settings: ResolvedEngineSettings,
    ): Intent = SystemNnnHost.createLaunchIntent(
        context, File(path), game.title, game.uri,
        settings.systemNnnFullscreen, settings.systemNnnReadingSize,
        settings.systemNnnExeAnalysis, settings.systemNnnDebugMode,
    ).apply {
        // 引擎不保存副本身份，传回原始目录作为历史设置键的兼容来源。
        SystemNnnGameDirectory.resolve(game.uri)?.absolutePath?.let {
            putExtra(LaunchContract.RUNTIME_MODULE_SOURCE_IDENTITY_PATH, it)
        }
    }
}
