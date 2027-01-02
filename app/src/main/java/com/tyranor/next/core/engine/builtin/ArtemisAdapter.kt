package com.tyranor.next.core.engine.builtin

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Log
import com.akira.tyranoemu.remote.ArtemisActivityClean
import com.core.engine.ArtemisVersion
import com.core.engine.LaunchContract
import com.core.nativeplugin.NativePluginConstants
import com.core.nativeplugin.NativeRuntimePack
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.graphics.GraphicsLaunchPolicy
import com.tyranor.next.core.engine.graphics.putGraphicsExtras
import com.tyranor.next.core.game.launch.ArtemisEngineFingerprintDetector
import com.tyranor.next.core.game.launch.EngineLauncher
import com.tyranor.next.core.game.launch.LaunchResult
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.scan.GameDirFingerprint
import com.tyranor.next.core.game.storage.EngineDetectionRepository
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.GraphicsCapabilities
import com.tyranor.next.core.settings.GraphicsFamily
import com.tyranor.next.core.settings.ResolvedEngineSettings
import com.tyranor.next.core.unpack.ArtemisPfsUnpacker

private const val TAG = "ArtemisAdapter"

private val ARTEMIS_DEFAULT_FALLBACK_CHAIN = listOf(
    EngineSettingsStore.ART_ENGINE_V2,
    EngineSettingsStore.ART_ENGINE_V1,
    EngineSettingsStore.ART_ENGINE_V6,
)

private val artemisVariants: Map<String, BuiltinLaunchPlan> = buildMap {
    for (version in ArtemisVersion.values()) {
        val activity = version.activityClass.asSubclass(Activity::class.java)
        val plan = BuiltinLaunchPlan(activity, NativeRuntimePack.PACK_IJK, packOptional = true)
        put(version.id, plan)
        put(version.legacyId, plan)
    }
    put(
        EngineSettingsStore.ART_KERNEL_CLEAN,
        BuiltinLaunchPlan(ArtemisActivityClean::class.java, NativeRuntimePack.PACK_IJK, packOptional = true),
    )
}

internal val artemisAdapter = ArtemisAdapter()

/**
 * Artemis 宿主：官方内核在运行库包准备之后、Intent 构建之前执行基础补丁、Android 设置与
 * 自动版本/回退链选择；自研 clean 内核固定走独立宿主，仅检查归一化日志状态。
 * 所有选择状态只存在于本次调用返回值中，失败以类型化结果返回。
 */
internal class ArtemisAdapter : BuiltinEngineAdapter(
    EngineType.ARTEMIS,
    artemisVariants.getValue(ArtemisVersion.V1.id),
    artemisVariants,
) {
    /** 纯 Intent 构造入口（不执行补丁、Android 设置写入与历史记忆查询）；真实启动走 [buildDispatchIntent]。 */
    override fun buildIntent(
        context: Context,
        path: String,
        game: ScanGame,
        settings: ResolvedEngineSettings,
    ): Intent = requireNotNull(
        buildArtemisDispatchIntent(context, path, game, settings, patchChoice = null, prepare = false).intent,
    ) { "Artemis dispatch intent missing" }

    override suspend fun buildDispatchIntent(
        context: Context,
        game: ScanGame,
        path: String,
        settings: ResolvedEngineSettings,
        patchChoice: EngineLauncher.ArtemisPatchChoice?,
        prepared: BuiltinPrepareResult,
    ): BuiltinDispatchIntent = buildArtemisDispatchIntent(context, path, game, settings, patchChoice, prepare = true)

    /**
     * [prepare] 为 true 时执行真实启动前准备（基础补丁、Android 设置写入与历史记忆查询）；
     * 同步 [buildIntent] 仅作纯 Intent 构造入口，不写游戏目录也不访问历史记忆。
     */
    private fun buildArtemisDispatchIntent(
        context: Context,
        path: String,
        game: ScanGame,
        settings: ResolvedEngineSettings,
        patchChoice: EngineLauncher.ArtemisPatchChoice?,
        prepare: Boolean,
    ): BuiltinDispatchIntent {
        if (isArtemisCleanKernel(settings.artKernel)) {
            if (artemisCleanKernelNormalizationBlocked(path, prepare)) {
                return BuiltinDispatchIntent(failure = LaunchResult.Failure.ArtemisNormalizationBlocked)
            }
            return BuiltinDispatchIntent(intent = buildArtemisCleanIntent(context, path, game))
        }
        // 版本/补丁策略的覆盖值已在解析器内走白名单，非法持久化值回退全局。
        var version = settings.artVersion
        var autoPatch = settings.artAutoPatch
        val androidSettings = ArtemisPfsUnpacker.AndroidSettings(
            resolution = settings.artResolution,
            sideCut = settings.artSideCut,
            surfaceCacheSize = settings.artSurfaceCacheSize,
            fontCacheSize = settings.artFontCacheSize,
            powerSaving = settings.artPowerSaving,
        )
        when (patchChoice) {
            EngineLauncher.ArtemisPatchChoice.ONCE,
            EngineLauncher.ArtemisPatchChoice.ALWAYS -> autoPatch = EngineSettingsStore.AUTO_PATCH_AUTO
            EngineLauncher.ArtemisPatchChoice.NEVER -> autoPatch = EngineSettingsStore.AUTO_PATCH_OFF
            null -> Unit
        }
        if (prepare) {
            if (!applyArtemisBasePatchIfNeeded(path, autoPatch)) {
                return BuiltinDispatchIntent(failure = LaunchResult.Failure.ArtemisNormalizationBlocked)
            }
            when (ArtemisPfsUnpacker.applyAndroidSettings(path, androidSettings)) {
                ArtemisPfsUnpacker.AndroidSettingsResult.APPLIED -> Unit
                ArtemisPfsUnpacker.AndroidSettingsResult.NORMALIZATION_BLOCKED -> {
                    return BuiltinDispatchIntent(failure = LaunchResult.Failure.ArtemisNormalizationBlocked)
                }
                ArtemisPfsUnpacker.AndroidSettingsResult.UNAVAILABLE -> {
                    return BuiltinDispatchIntent(failure = LaunchResult.Failure.ArtemisSettingsUnavailable)
                }
            }
        }
        // 自动补丁=off 时禁用自动回退；否则 auto 版本启用兼容回退
        val auto = artemisAutoFallbackEnabled(version, autoPatch)
        var fallbackVersions = listOf(version)
        var planReason = "manual"
        if (auto) {
            // 自动识别缓存：优先命中 DB 记忆（含引擎子进程经 prefs 写回的
            // 成功版本，consume-and-clear 归一）；指纹变化即失效，重走特征识别。
            val pathHash = Integer.toHexString(path.hashCode())
            val fingerprint = if (prepare) GameDirFingerprint.compute(path) else null
            val remembered = if (prepare) {
                EngineDetectionRepository.lookupArtemisBlocking(context, game.uri, pathHash, fingerprint)
            } else {
                null
            }
            if (remembered != null) {
                version = remembered
                fallbackVersions = fallbackChainStartingWith(remembered)
                planReason = "history"
                Log.i(
                    TAG,
                    "Artemis auto history hit hash=$pathHash version=$version chain=${fallbackVersions.joinToString(",")} fingerprint=$fingerprint",
                )
            } else {
                val plan = ArtemisEngineFingerprintDetector.buildAutoPlan(path)
                version = plan.initialVersion
                fallbackVersions = plan.fallbackVersions
                planReason = plan.reason
                if (prepare) {
                    Log.i(
                        TAG,
                        "Artemis auto fingerprint selected hash=$pathHash version=$version chain=${fallbackVersions.joinToString(",")} reason=$planReason",
                    )
                }
            }
        }
        // 归一/过滤与宿主 ArtemisVersion.find 同一口径：历史配置残留的已删除版本 id（3/4/5）或
        // legacy id 先归一到可用版本，候选链按当前可用集合过滤后再定位 index。
        val selection = selectArtemisDispatch(version, fallbackVersions)
        return BuiltinDispatchIntent(
            intent = Intent(context, selection.activity).apply {
                putExtra(LaunchContract.PATH, path)
                putExtra(LaunchContract.GAME_PATH, path)
                putExtra(LaunchContract.ROOT_URI, game.uri)
                putExtra(LaunchContract.LAUNCH_TARGET, game.launchTarget)
                putExtra(LaunchContract.LAUNCH_MODE, LaunchContract.LAUNCH_MODE_ARTEMIS)
                putExtra(LaunchContract.SCOPED_SAVE_DIR, false)
                // 按实际首选库设置门禁，保留原始请求供后续候选重新判定。
                putArtemisGraphicsSettings(settings, selection.version)
                // artemis_loader 按 "lib<engineLibName>.so" 拼路径，需传库名（不带 lib 前缀）
                putExtra(LaunchContract.ENGINE_LIB_NAME, selection.libraryName)
                putExtra(LaunchContract.ARTEMIS_AUTO_FALLBACK, auto)
                putExtra(LaunchContract.ARTEMIS_FALLBACK_STAGE, selection.stage)
                putExtra(LaunchContract.ARTEMIS_CURRENT_VERSION, selection.version)
                putExtra(LaunchContract.ARTEMIS_FALLBACK_VERSIONS, selection.fallbackVersions.joinToString(","))
                putExtra(LaunchContract.ARTEMIS_FALLBACK_INDEX, selection.fallbackIndex)
                putExtra(LaunchContract.ARTEMIS_AUTO_PLAN_REASON, planReason)
            },
        )
    }

    /**
     * 自研内核启动 Intent：独立 Activity/进程 + `artemis-clean` 库名。
     * 不写 PFS 基础补丁与 system.ini（该内核直接从游戏包内读取配置/资源，散装补丁无意义），
     * 不传回退链（严格自研）。方向由统一出口写入主进程判定的具体单向横屏值。
     */
    private fun buildArtemisCleanIntent(
        context: Context,
        path: String,
        game: ScanGame,
    ): Intent = Intent(context, ArtemisActivityClean::class.java).apply {
        putExtra(LaunchContract.PATH, path)
        putExtra(LaunchContract.GAME_PATH, path)
        putExtra(LaunchContract.ROOT_URI, game.uri)
        putExtra(LaunchContract.LAUNCH_TARGET, game.launchTarget)
        putExtra(LaunchContract.LAUNCH_MODE, LaunchContract.LAUNCH_MODE_ARTEMIS)
        putExtra(LaunchContract.SCOPED_SAVE_DIR, false)
        // artemis_loader 按 "lib<engineLibName>.so" 拼路径，需传库名（不带 lib 前缀）
        putExtra(LaunchContract.ENGINE_LIB_NAME, NativePluginConstants.ARTEMIS_CLEAN_ENGINE_LIB_NAME)
        putExtra(LaunchContract.ARTEMIS_AUTO_FALLBACK, false)
        putExtra(LaunchContract.ARTEMIS_CURRENT_VERSION, "clean")
    }
}


/** 官方内核携带滤镜请求，不通过增强选项隐式改写版本或回退链。 */
private fun Intent.putArtemisGraphicsSettings(settings: ResolvedEngineSettings, version: String) {
    putGraphicsExtras(
        GraphicsLaunchPolicy.artemisExtras(
            settings.artGraphics,
            GraphicsCapabilities.forRuntime(GraphicsFamily.ARTEMIS, settings.artKernel, version),
        ),
    )
}

/**
 * RinneMobile 的 Artemis 启动链路会在启动前补齐部分 PFS 打包游戏所需的基础文件。
 * “启动时询问”策略已由 UI 层弹窗确认（needsArtemisPatchConfirm），到达这里时
 * ask 已按弹窗结果改写为 auto/off：auto（含 ask 遗留路径）幂等自动补丁，off 跳过。
 */
internal fun applyArtemisBasePatchIfNeeded(path: String, strategy: String): Boolean {
    val pendingJournal = ArtemisPfsUnpacker.hasPendingNormalizationJournal(path)
    if (strategy == EngineSettingsStore.AUTO_PATCH_OFF) return !pendingJournal
    if (!ArtemisPfsUnpacker.needsBasePatch(path)) return true
    if (ArtemisPfsUnpacker.applyBasePatch(path)) return true
    return !ArtemisPfsUnpacker.hasPendingNormalizationJournal(path)
}

/** 自研 clean-room 内核开关：只读取已解析的生效内核值。 */
internal fun isArtemisCleanKernel(kernel: String): Boolean =
    kernel == EngineSettingsStore.ART_KERNEL_CLEAN

internal fun artemisCleanKernelNormalizationBlocked(path: String, prepare: Boolean): Boolean =
    prepare && ArtemisPfsUnpacker.hasPendingNormalizationJournal(path)

/** 自动补丁=off 时禁用自动回退；否则 auto 版本启用兼容回退。 */
internal fun artemisAutoFallbackEnabled(version: String, autoPatch: String): Boolean =
    version == EngineSettingsStore.ART_ENGINE_AUTO && autoPatch != EngineSettingsStore.AUTO_PATCH_OFF

internal fun fallbackChainStartingWith(version: String): List<String> =
    (listOf(version) + ARTEMIS_DEFAULT_FALLBACK_CHAIN.filterNot { it == version }).distinct()

internal fun artemisFallbackStage(version: String): Int =
    (ArtemisVersion.requested(version) ?: ArtemisVersion.V1).fallbackStage()

internal fun artemisActivityAndLib(version: String): Pair<Class<*>, String> =
    (ArtemisVersion.requested(version) ?: ArtemisVersion.V1).let { it.activityClass to it.engineLibraryName }

/** 版本归一后的当前版本 id：旧库/旧配置残留的已删除版本 id 或未知值统一回退 V1。 */
internal fun normalizedArtemisVersion(version: String?): String =
    (ArtemisVersion.requested(version) ?: ArtemisVersion.V1).id

/** 一次官方内核分发的版本/回退链与宿主选择结果；纯数据，仅本次调用使用。 */
internal data class ArtemisDispatchSelection(
    val version: String,
    val activity: Class<*>,
    val libraryName: String,
    val fallbackVersions: List<String>,
    val fallbackIndex: Int,
    val stage: Int,
)

/**
 * 归一当前版本、过滤候选回退链并在过滤后的列表上定位 index（宿主会丢弃不可用版本却沿用原
 * index，所以过滤后重算）；同时按同一版本口径选择 Activity、库名与回退阶段。
 */
internal fun selectArtemisDispatch(
    version: String,
    fallbackVersions: List<String> = listOf(version),
): ArtemisDispatchSelection {
    val normalized = normalizedArtemisVersion(version)
    val availableFallbacks = fallbackVersions.mapNotNull { ArtemisVersion.find(it)?.id }.distinct()
    val dispatchFallbacks = (listOf(normalized) + availableFallbacks).distinct()
    val (activity, libraryName) = artemisActivityAndLib(version)
    return ArtemisDispatchSelection(
        version = normalized,
        activity = activity,
        libraryName = libraryName,
        fallbackVersions = dispatchFallbacks,
        fallbackIndex = dispatchFallbacks.indexOf(normalized).coerceAtLeast(0),
        stage = artemisFallbackStage(version),
    )
}
