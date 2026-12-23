package com.tyranor.next.core.game.scan

import android.content.Context

/** 内置表同步自 engine/nitrosharp/profiles.json。与 MAGES. 共用清单格式，但独立缓存，只匹配文件。 */
internal object N2SystemGameCatalog {
    const val HOST_PACKAGE = "com.tyranor.next.n2system"

    private val builtIn = ImpactoGameCatalog.Rules(
        games = listOf(
            ImpactoGameCatalog.Game(
                profileId = "ch-noah",
                title = "CHAOS;HEAD NOAH",
                requiredEntries = setOf("nss/boot.nss", "cg.npa", "system.npa", "bgm.afs", "voice.afs"),
                excludedEntries = setOf("script.mpk"),
            ),
        ),
        unsupportedLayouts = emptyList(),
    )

    @Volatile
    var rules = builtIn
        private set

    fun refresh(context: Context) {
        when (val result = ImpactoHostProfiles.load(context, HOST_PACKAGE)) {
            is ImpactoHostProfiles.Load.Loaded -> rules = result.rules
            ImpactoHostProfiles.Load.Unavailable -> rules = builtIn
            ImpactoHostProfiles.Load.Failed -> Unit // 暂时读取失败时沿用上次快照。
        }
    }

    fun matches(files: Set<String>, snapshot: ImpactoGameCatalog.Rules = rules): Boolean =
        snapshot.games.any { game ->
            files.containsAll(game.requiredEntries) && game.excludedEntries.none { it in files }
        }

    /** 仅在精确规则和其他引擎均未命中时尝试；表外布局不推断具体作品。 */
    fun looksLikeUnverifiedGame(files: Set<String>): Boolean {
        fun has(path: String) = files.any { it.equals(path, ignoreCase = true) }
        return (has("nss.npa") || has("nss/boot.nss")) &&
            has("cg.npa") && has("system.npa") && !has("script.mpk")
    }
}
