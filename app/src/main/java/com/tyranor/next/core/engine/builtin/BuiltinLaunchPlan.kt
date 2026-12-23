package com.tyranor.next.core.engine.builtin

import android.app.Activity
import com.core.nativeplugin.NativeRuntimePack

/** 内置引擎启动所需的运行库包及其是否可降级。 */
internal data class BuiltinRuntimePack(
    val id: String,
    val optional: Boolean = false,
)

/** 只描述本次内置分发。discriminator 为共享宿主的 TYPE 或 GAMES_ENGINE。 */
internal data class BuiltinLaunchPlan(
    val activity: Class<out Activity>,
    val pack: String? = null,
    val discriminator: String? = null,
    val packOptional: Boolean = false,
) {
    val optionalPack: Boolean get() = pack != null && packOptional

    val runtimePack: BuiltinRuntimePack? get() = pack?.let { BuiltinRuntimePack(it, optionalPack) }
}
