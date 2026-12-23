package com.tyranor.next.core.engine.builtin

/** 内置引擎运行库包准备结果。 */
internal sealed interface BuiltinRuntimePackResult {
    data object Ready : BuiltinRuntimePackResult
    data class MissingRequired(val packId: String) : BuiltinRuntimePackResult
}

/**
 * 按声明顺序准备内置运行库包。
 *
 * 必要包失败立即返回，不再尝试后续包；可选包失败回调后继续。
 * 纯函数，不访问 Android Context 或宿主状态。
 */
internal fun ensureBuiltinRuntimePacks(
    dependencies: List<BuiltinRuntimePack>,
    ensure: (String) -> Boolean,
    onOptionalUnavailable: (String) -> Unit = {},
): BuiltinRuntimePackResult {
    for (dependency in dependencies) {
        if (ensure(dependency.id)) continue
        if (dependency.optional) {
            onOptionalUnavailable(dependency.id)
            continue
        }
        return BuiltinRuntimePackResult.MissingRequired(dependency.id)
    }
    return BuiltinRuntimePackResult.Ready
}
