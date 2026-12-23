package com.tyranor.next.core.engine.builtin

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import com.core.diagnostics.DiagnosticCode
import com.core.diagnostics.DiagnosticContext
import com.core.diagnostics.DiagnosticDetails
import com.core.diagnostics.DiagnosticSeverity
import com.core.diagnostics.DiagnosticSource
import com.core.diagnostics.Diagnostics
import com.core.engine.EngineSessionRegistry
import com.core.engine.LaunchContract
import com.core.rpgmaker.RpgMakerActivity
import com.core.tyrano.TyranoActivity
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.launch.EngineLauncher
import com.tyranor.next.core.game.model.GamePathUtils
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.ResolvedEngineSettings
import java.io.File

internal val tyranoAdapter = WebHostAdapter(
    EngineType.TYRANO,
    BuiltinLaunchPlan(TyranoActivity::class.java, discriminator = "Tyrano"),
)

internal val vnAdapter = WebHostAdapter(
    EngineType.VN,
    BuiltinLaunchPlan(TyranoActivity::class.java, discriminator = "VN"),
)

internal val webOtherAdapter = WebHostAdapter(
    EngineType.WEB_OTHER,
    BuiltinLaunchPlan(TyranoActivity::class.java, discriminator = "WebOther"),
)

internal val rpgMvAdapter = WebHostAdapter(
    EngineType.RPG_MV,
    BuiltinLaunchPlan(TyranoActivity::class.java, discriminator = "RPG"),
    mapOf(
        EngineSettingsStore.RPG_MV_V1 to
            BuiltinLaunchPlan(RpgMakerActivity::class.java, discriminator = "RPG"),
        EngineSettingsStore.RPG_MV_V2 to
            BuiltinLaunchPlan(RpgMakerActivity::class.java, discriminator = "RPG"),
    ),
)

internal val rpgMzAdapter = WebHostAdapter(
    EngineType.RPG_MZ,
    BuiltinLaunchPlan(TyranoActivity::class.java, discriminator = "RMMZ"),
    mapOf(
        EngineSettingsStore.RPG_MZ_V2 to
            BuiltinLaunchPlan(RpgMakerActivity::class.java, discriminator = "RMMZ"),
    ),
)

/** 宿主替换诊断事件。 */
private val HOST_REPLACED =
    DiagnosticCode("APP_HOST_REPLACED", DiagnosticSource.APP, "LAUNCH", "EXIT", DiagnosticSeverity.INFO)

/**
 * 内置 Web / RPG Maker 宿主：Tyrano、VN、WebOther 与 MV/MZ 共用同一组 WebView 宿主设置；
 * MV/MZ 按生效版本选择 Tyrano 宿主或独立 RpgMaker 宿主。Intent 参数与旧内联分支逐项一致。
 */
internal class WebHostAdapter(
    engine: EngineType,
    defaultPlan: BuiltinLaunchPlan,
    variants: Map<String, BuiltinLaunchPlan> = emptyMap(),
) : BuiltinEngineAdapter(engine, defaultPlan, variants) {
    private val webType: String = webLaunchType(engine)

    override suspend fun buildDispatchIntent(
        context: Context,
        game: ScanGame,
        path: String,
        settings: ResolvedEngineSettings,
        patchChoice: EngineLauncher.ArtemisPatchChoice?,
        prepared: BuiltinPrepareResult,
    ): BuiltinDispatchIntent = BuiltinDispatchIntent(
        intent = buildIntent(context, path, game, settings),
        beforeStart = if (isRpgWebEngine(engine)) ::beforeStart else null,
    )

    private fun beforeStart(context: Context, intent: Intent) {
        val component = intent.component ?: return
        if (component.packageName != context.packageName) return
        val targetIsRpgMaker = rpgReplacementTargetIsRpgMaker(component.className) ?: return
        val path = intent.getStringExtra(LaunchContract.PATH)?.takeIf { it.isNotBlank() } ?: return
        stopOppositeRpgHost(context, targetIsRpgMaker, webSessionGameDir(path))
    }

    override fun buildIntent(
        context: Context,
        path: String,
        game: ScanGame,
        settings: ResolvedEngineSettings,
    ): Intent {
        // Tyrano 与 RPG Maker Web 共用同一组 WebView 宿主设置。
        val scoped = settings.webScopedSaveDir
        val rpgMakerModEnabled = settings.rpgMakerModEnabled
        val scopedSaveRoot = if (scoped) {
            context.getExternalFilesDir(null)?.let { external ->
                File(File(File(external, "save"), "tyrano"), GamePathUtils.safeSaveName(path)).absolutePath
            }
        } else {
            null
        }
        // v1/v2 由独立 rpgmaker 运行时（:rpgmaker 进程）承载；v0 与 MZ v1（占位版本）
        // 走 Tyrano 宿主且不传版本 extras。
        // 版本/legacy 读取仅在 RPG 会话进行，Tyrano/VN/WebOther 启动路径零新增开销。
        val rpgSession = isRpgWebEngine(engine)
        val rpgMakerVersion = if (rpgSession) rpgWebVersion(engine, settings) else null
        val rpgLegacyRenderer = if (rpgSession) settings.rpgLegacyRenderer else false
        val targetPlan = resolve(rpgMakerVersion)
        val useRpgMakerRuntime = rpgSession && targetPlan.activity == RpgMakerActivity::class.java
        return Intent(context, targetPlan.activity).apply {
            putExtra(LaunchContract.PATH, path)
            putExtra(LaunchContract.GAME_PATH, path)
            putExtra(LaunchContract.PROJECT_ROOT, path)
            putExtra(LaunchContract.GAME_DIR, path)
            putExtra(LaunchContract.ROOT_URI, game.uri)
            putExtra(LaunchContract.LAUNCH_TARGET, game.launchTarget)
            putExtra(LaunchContract.TYPE, webType)
            putExtra(LaunchContract.LAUNCH_MODE, "internal.${webType.lowercase()}")
            // Tyrano / WebOther / VN：固定端口（WebView 存储按 origin 隔离，随机会丢存档）
            if (engine == EngineType.TYRANO || engine == EngineType.WEB_OTHER || engine == EngineType.VN) {
                putExtra(LaunchContract.WEB_SHELL_PORT, settings.webShellPort)
            }
            putExtra(LaunchContract.SCOPED_SAVE_DIR, scoped)
            scopedSaveRoot?.let { putExtra(LaunchContract.SCOPED_SAVE_ROOT, it) }
            putExtra(LaunchContract.WEB_EXTERNAL_NETWORK, settings.webExternalNetwork)
            putExtra(LaunchContract.RPG_MAKER_MOD_ENABLED, rpgMakerModEnabled)
            putExtra(LaunchContract.RPG_MAKER_MOD_GAME_ID, game.uri)
            if (useRpgMakerRuntime) {
                rpgMakerVersion?.let { putExtra(LaunchContract.RPG_MAKER_VERSION, it) }
                putExtra(LaunchContract.RPG_LEGACY_RENDERER, rpgLegacyRenderer)
                // MV v2 与 MZ v2：Steam 客户端兼容（v1 无真 fs 桥、v0 走 TyranoActivity，均不注入）
                putExtra(LaunchContract.RPG_STEAM_COMPAT, settings.rpgSteamCompat)
                // MZ 专有：Effekseer 闸门与音频流式解码。MV 会话不下发，宿主按缺省值与
                // 引擎类型门控（见 RpgMakerActivity 的 RPG_EFFEKSEER_MODE 读取）。
                if (engine == EngineType.RPG_MZ) {
                    putExtra(LaunchContract.RPG_EFFEKSEER_MODE, settings.rpgEffekseerMode)
                    putExtra(LaunchContract.RPG_AUDIO_STREAMING, settings.rpgAudioStreaming)
                }
            }
        }
    }

    private fun stopOppositeRpgHost(context: Context, targetIsRpgMaker: Boolean, sessionGameDir: String?) {
        if (sessionGameDir.isNullOrBlank()) return
        val oppositeHost = oppositeRpgHostName(targetIsRpgMaker)
        val registered = EngineSessionRegistry.currentGame(context, oppositeHost) ?: return
        if (!shouldReplaceOppositeRpgHost(registered, sessionGameDir)) return
        val oppositeSuffix = oppositeRpgProcessSuffix(targetIsRpgMaker)
        runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            am?.runningAppProcesses
                ?.filter { it.uid == android.os.Process.myUid() && it.processName == context.packageName + oppositeSuffix }
                ?.forEach { processInfo ->
                    runCatching {
                        Diagnostics.record(
                            HOST_REPLACED,
                            DiagnosticContext(engine = oppositeSuffix.drop(1).uppercase()),
                            DiagnosticDetails(status = processInfo.pid),
                        )
                        android.os.Process.killProcess(processInfo.pid)
                    }
                }
        }
    }
}

/** Web/RPG Maker 的 Web 类型值：宿主 TYPE 与 LAUNCH_MODE 后缀的唯一来源。 */
internal fun webLaunchType(engine: EngineType): String = when (engine) {
    EngineType.RPG_MV -> "RPG"
    EngineType.RPG_MZ -> "RMMZ"
    EngineType.VN -> "VN"
    EngineType.WEB_OTHER -> "WebOther"
    else -> "Tyrano"
}

/** 仅 RPG 会话读取对应引擎的版本偏好，非 RPG Web 类型不读取版本。 */
internal fun webRpgVersion(
    engine: EngineType,
    rpgMvVersion: String,
    rpgMzVersion: String,
): String? = when (engine) {
    EngineType.RPG_MV -> rpgMvVersion
    EngineType.RPG_MZ -> rpgMzVersion
    else -> null
}

/** 仅信任已构建的目标组件，未知组件不触发相反宿主回收。 */
internal fun rpgReplacementTargetIsRpgMaker(activityName: String): Boolean? = when (activityName) {
    RpgMakerActivity::class.java.name -> true
    TyranoActivity::class.java.name -> false
    else -> null
}

/** 会话目录归一：路径指向文件时取其父目录，否则保留目录本身。 */
internal fun webSessionGameDir(path: String, isFile: Boolean = File(path).isFile): String? =
    (if (isFile) File(path).parentFile else File(path))?.absolutePath

private fun isRpgWebEngine(engine: EngineType): Boolean =
    engine == EngineType.RPG_MV || engine == EngineType.RPG_MZ

private fun rpgWebVersion(engine: EngineType, settings: ResolvedEngineSettings): String? =
    webRpgVersion(engine, settings.rpgMvVersion, settings.rpgMzVersion)

internal fun oppositeRpgHostName(targetIsRpgMaker: Boolean): String =
    if (targetIsRpgMaker) EngineSessionRegistry.HOST_TYRANO else EngineSessionRegistry.HOST_RPGMAKER

internal fun oppositeRpgProcessSuffix(targetIsRpgMaker: Boolean): String =
    if (targetIsRpgMaker) ":tyrano" else ":rpgmaker"

/** 会话登记目录与本游戏目录是否同一处：优先 canonicalPath，失败回退字符串相等。 */
internal fun sameRpgSessionDirectory(
    registered: String,
    sessionGameDir: String,
    canonicalPath: (String) -> String = { File(it).canonicalPath },
): Boolean = try {
    canonicalPath(registered) == canonicalPath(sessionGameDir)
} catch (_: Throwable) {
    registered == sessionGameDir
}

/** 仅当对方宿主登记的当前游戏与本游戏一致时才回收对方进程，绝不误杀异游戏会话。 */
internal fun shouldReplaceOppositeRpgHost(
    registered: String?,
    sessionGameDir: String?,
    canonicalPath: (String) -> String = { File(it).canonicalPath },
): Boolean {
    if (registered.isNullOrBlank() || sessionGameDir.isNullOrBlank()) return false
    return sameRpgSessionDirectory(registered, sessionGameDir, canonicalPath)
}
