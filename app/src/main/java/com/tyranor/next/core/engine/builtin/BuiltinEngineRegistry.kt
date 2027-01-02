package com.tyranor.next.core.engine.builtin

import android.app.Activity
import com.core.rpgmaker.RpgMakerActivity
import com.core.tyrano.TyranoActivity
import com.core.xsys4.Xs4AuditActivity
import com.core.xsys4.Xs4ManualActivity
import com.ies_net.artemis.VideoViewActivity
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.settings.ResolvedEngineSettings

/** 每个内置类型只能登记一次。 */
internal object BuiltinEngineRegistry {
    val migrated: Map<EngineType, BuiltinEngineAdapter> = index(
        listOf(
            kirikiriAdapter,
            fvpAdapter,
            senaAdapter,
            siglusAdapter,
            onsAdapter,
            realliveAdapter,
            avg32Adapter,
            uk2Adapter,
            xs35Adapter,
            xs4Adapter,
            cmvsAdapter,
            ocs2Adapter,
            mkxpAdapter,
            ethornellAdapter,
            systemNnnAdapter,
            artemisAdapter,
            tyranoAdapter,
            vnAdapter,
            webOtherAdapter,
            rpgMvAdapter,
            rpgMzAdapter,
        ),
    )

    internal fun <T : BuiltinEngineAdapter> index(adapters: Collection<T>): Map<EngineType, T> =
        buildMap {
            for (adapter in adapters) {
                check(put(adapter.engine, adapter) == null) { "Duplicate built-in engine: ${adapter.engine}" }
            }
        }

    fun resolve(engine: EngineType, version: String? = null): BuiltinLaunchPlan? =
        migrated[engine]?.resolve(version)

    /**
     * 内置引擎的运行库包依赖。KIRIKIRI 按生效内核选择变体（不能使用引擎版本），
     * 其余内置类型的依赖与版本无关；非内置类型返回空列表。
     */
    fun runtimePacks(engine: EngineType, settings: ResolvedEngineSettings): List<BuiltinRuntimePack> {
        val version = if (engine == EngineType.KIRIKIRI) settings.krKernel else null
        return listOfNotNull(resolve(engine, version)?.runtimePack)
    }

    enum class Role { GAME, AUDIT, MANUAL, VIDEO }

    data class Identity(val role: Role, val playtimeEngine: EngineType?)

    // 两个 Web 宿主均兼容旧 TYPE。其他共享宿主必须匹配自己的标签。
    private fun canonical(activity: Class<out Activity>): Class<out Activity> =
        if (activity == RpgMakerActivity::class.java) TyranoActivity::class.java else activity

    private val byActivity by lazy {
        buildMap<Pair<Class<out Activity>, String?>, EngineType> {
            for ((engine, adapter) in migrated) {
                for (plan in adapter.plans) {
                    val key = canonical(plan.activity) to plan.discriminator
                    val previous = put(key, engine)
                    check(previous == null || previous == engine) { "Ambiguous built-in host: $key" }
                }
            }
        }
    }

    /** 只对照静态身份。会话是否实际计时仍由宿主状态决定，包括 Sena 的启动失败。 */
    fun identify(activity: Class<out Activity>, discriminator: String? = null): Identity? = when (activity) {
        Xs4AuditActivity::class.java -> Identity(Role.AUDIT, null)
        Xs4ManualActivity::class.java -> Identity(Role.MANUAL, null)
        VideoViewActivity::class.java -> Identity(Role.VIDEO, EngineType.ARTEMIS)
        else -> {
            val host = canonical(activity)
            val engine = byActivity[host to discriminator] ?: byActivity[host to null]
            engine?.let { Identity(Role.GAME, it) }
        }
    }
}
