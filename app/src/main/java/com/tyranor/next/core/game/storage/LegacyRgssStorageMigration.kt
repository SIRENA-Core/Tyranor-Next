package com.tyranor.next.core.game.storage

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.ScanGame

/**
 * 第 5 项枚举切换的旧 RGSS 记录迁移（纯函数与常量部分，便于 JVM 回归）。
 *
 * 旧版本把 RGSS 游戏记为 `RPGMAKER`（含 `internal.rpgmxp` / `internal.rpgmvx` /
 * `internal.rpgmvxace` / `internal.mkxp-z` 等外置模块别名）。新枚举统一为 [EngineType.MKXP_Z]：
 * - 读取路径经 [com.tyranor.next.core.engine.parseStoredEngineType] 兼容旧名，不降级为 UNKNOWN；
 * - 落库迁移在事务内按 URI 原地 `UPDATE games SET engine = ... WHERE engine = 'RPGMAKER'`，
 *   不删再插，不改写 URI、标题、封面、分组/标签、最近打开、游玩时长、单游戏覆盖或别名提示；
 * - 迁移幂等，只命中精确旧值，因此不会覆盖第三方运行时绑定（`RUNTIME_MODULE` / 其他引擎）或
 *   已是新枚举的记录；
 * - 旧外置别名保留为元数据提示，不映射为其他引擎。
 */
internal object LegacyRgssStorageMigration {
    /** 历史持久化数据中的旧 RGSS 枚举名（仅作兼容输入）。 */
    const val LEGACY_ENGINE_NAME: String = "RPGMAKER"

    /** 新 RGSS 枚举名；与 [EngineType.MKXP_Z] 的 `name` 保持一致。 */
    const val CURRENT_ENGINE_NAME: String = "MKXP_Z"

    /** 旧记录中可能出现的 RGSS 子运行时别名（仅元数据提示，不改写为其他引擎）。 */
    val LEGACY_ALIASES: Set<String> = setOf(
        "internal.rpgmxp",
        "internal.rpgmvx",
        "internal.rpgmvxace",
        "internal.mkxp-z",
    )

    /**
     * 纯列表转换：把仍为旧枚举 [EngineType.RPGMAKER] 的记录原地改为 [EngineType.MKXP_Z]；
     * 其他引擎（含第三方运行时绑定）原样保留，连续调用两次结果一致。
     */
    fun normalizeEngine(games: List<ScanGame>): List<ScanGame> = games.map { game ->
        if (game.engine == EngineType.RPGMAKER) game.copy(engine = EngineType.MKXP_Z) else game
    }

    /** 是否需要把持久化值从旧 RGSS 枚举名迁移为新枚举名（精确匹配，不触碰其他值）。 */
    fun needsEngineMigration(storedEngine: String?): Boolean = storedEngine == LEGACY_ENGINE_NAME
}
