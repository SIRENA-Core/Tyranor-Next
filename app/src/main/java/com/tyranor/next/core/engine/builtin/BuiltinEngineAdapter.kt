package com.tyranor.next.core.engine.builtin

import android.content.Context
import android.content.Intent
import bridge.KrSafMirror
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.launch.EngineLauncher
import com.tyranor.next.core.game.launch.LaunchResult
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.settings.ResolvedEngineSettings

/** 仅消费已选定的内核或版本。在此之前由原启动流程完成设置合并、指纹识别和回退。 */
internal open class BuiltinEngineAdapter(
    val engine: EngineType,
    private val defaultPlan: BuiltinLaunchPlan,
    private val variants: Map<String, BuiltinLaunchPlan> = emptyMap(),
) {
    fun resolve(version: String? = null): BuiltinLaunchPlan =
        version?.let(variants::get) ?: defaultPlan

    val plans = (variants.values + defaultPlan).distinct()

    /** 分发前置准备钩子：由启动编排在原准备时点调用，失败即中止启动，默认无准备。 */
    open suspend fun prepareLaunch(
        context: Context,
        game: ScanGame,
        path: String,
        settings: ResolvedEngineSettings,
        request: BuiltinPrepareRequest = BuiltinPrepareRequest(),
    ): BuiltinPrepareResult = BuiltinPrepareResult()

    /** 构建本次内置启动 Intent；固定宿主与共享 Web 宿主各自实现。 */
    open fun buildIntent(
        context: Context,
        path: String,
        game: ScanGame,
        settings: ResolvedEngineSettings,
    ): Intent = error("${engine.displayName} does not build built-in launch intents")

    /**
     * 在运行库包准备之后、Intent 共享附加与启动之前执行宿主专属准备并构建 Intent。
     * 默认委托 [buildIntent]；需要基于本次准备结果构建 Intent 或返回类型化失败的宿主覆盖此入口。
     * 状态只通过返回值传递，不写入适配器字段。
     */
    open suspend fun buildDispatchIntent(
        context: Context,
        game: ScanGame,
        path: String,
        settings: ResolvedEngineSettings,
        patchChoice: EngineLauncher.ArtemisPatchChoice? = null,
        prepared: BuiltinPrepareResult = BuiltinPrepareResult(),
    ): BuiltinDispatchIntent = BuiltinDispatchIntent(intent = buildIntent(context, path, game, settings))

    /** 分发前副作用钩子：由启动编排在 Intent 构建成功之后、真正分发之前调用，默认无操作。 */
    open fun beforeDispatch(context: Context, game: ScanGame, path: String, settings: ResolvedEngineSettings) = Unit
}

/** 分发 Intent 构建结果：预期失败以类型化原因返回，由启动编排直接返回且不进入附加/启动阶段。 */
internal data class BuiltinDispatchIntent(
    val intent: Intent? = null,
    val failure: LaunchResult.Failure? = null,
    /** 共享参数与最后一次取消检查通过后，紧邻 startActivity 执行。 */
    val beforeStart: ((Context, Intent) -> Unit)? = null,
    /** 本次请求的展示参数已附加，沿用目录准备时点。不得缓存到适配器。 */
    val afterPresentation: ((Context) -> Unit)? = null,
) {
    init {
        require((intent == null) != (failure == null)) {
            "BuiltinDispatchIntent requires exactly one of intent or failure"
        }
    }
}

/** 分发前置准备结果：可返回中止启动的类型化失败，或本次尝试专用的 CMVS 令牌 / KR SAF 镜像产物。 */
internal data class BuiltinPrepareResult(
    val failure: LaunchResult.Failure? = null,
    val dispatchToken: String? = null,
    val krSafMirror: KrSafMirror.Prepared? = null,
    /** mkxp-z 准备结果：只用于本次 Intent 构造，不跨请求缓存。 */
    val mkxpPrepared: com.tyranor.next.core.engine.mkxp.MkxpPreparedLaunch? = null,
)

/** 本次启动请求里与存档准备相关的可选项；不同宿主只读取自己需要的字段。 */
internal data class BuiltinPrepareRequest(
    val expectedSaveDirectoryKey: String? = null,
    val allowLegacySaveImport: Boolean = false,
)

/** 固定入口的内置宿主。参数写入只使用本次请求，不保留 Context 或游戏状态。 */
internal class FixedHostAdapter(
    engine: EngineType,
    plan: BuiltinLaunchPlan,
    private val beforeDispatchAction: (Context, ScanGame, String, ResolvedEngineSettings) -> Unit =
        { _, _, _, _ -> },
    private val prepareLaunchAction: suspend (
        Context,
        ScanGame,
        String,
        ResolvedEngineSettings,
        BuiltinPrepareRequest,
    ) -> BuiltinPrepareResult = { _, _, _, _, _ -> BuiltinPrepareResult() },
    private val write: (Context, ScanGame, String, ResolvedEngineSettings, Intent) -> Intent,
) : BuiltinEngineAdapter(engine, plan) {
    override suspend fun prepareLaunch(
        context: Context,
        game: ScanGame,
        path: String,
        settings: ResolvedEngineSettings,
        request: BuiltinPrepareRequest,
    ): BuiltinPrepareResult = prepareLaunchAction(context, game, path, settings, request)

    override fun beforeDispatch(context: Context, game: ScanGame, path: String, settings: ResolvedEngineSettings) {
        beforeDispatchAction(context, game, path, settings)
    }

    override fun buildIntent(context: Context, path: String, game: ScanGame, settings: ResolvedEngineSettings): Intent =
        write(context, game, path, settings, Intent(context, resolve().activity))
}
