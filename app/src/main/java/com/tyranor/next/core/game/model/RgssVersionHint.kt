package com.tyranor.next.core.game.model

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.mkxp.MkxpRgssVersion
import java.util.Locale

/**
 * 游戏展示用的 RGSS 版本提示：优先使用扫描时写入的版本，其次用启动目标归档后缀与
 * 旧外置别名作展示兜底（旧别名可能过期，仅用于 UI 名称，不参与启动模式判定）。
 */
fun ScanGame.rgssVersionHint(): MkxpRgssVersion? {
    if (engine != EngineType.MKXP_Z && engine != EngineType.RPGMAKER) return null
    detectedRgssVersion?.let { return it }
    val target = launchTarget.trim().lowercase(Locale.ROOT)
    when {
        target.endsWith(".rgssad") -> return MkxpRgssVersion.RGSS1
        target.endsWith(".rgss2a") -> return MkxpRgssVersion.RGSS2
        target.endsWith(".rgss3a") -> return MkxpRgssVersion.RGSS3
    }
    return when (externalModuleAlias?.trim()?.lowercase(Locale.ROOT)) {
        "internal.rpgmxp" -> MkxpRgssVersion.RGSS1
        "internal.rpgmvx" -> MkxpRgssVersion.RGSS2
        "internal.rpgmvxace" -> MkxpRgssVersion.RGSS3
        else -> null
    }
}
