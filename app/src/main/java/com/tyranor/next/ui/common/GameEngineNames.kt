package com.tyranor.next.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.tyranor.next.R
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.mkxp.MkxpRgssVersion
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.model.rgssVersionHint

/** 单个 RGSS 版本的完整引擎名称（游戏页、游戏盒与设置卡共用）。 */
fun rgssVersionDisplayName(version: MkxpRgssVersion?): String = when (version) {
    MkxpRgssVersion.RGSS1 -> "RPG Maker XP"
    MkxpRgssVersion.RGSS2 -> "RPG Maker VX"
    MkxpRgssVersion.RGSS3 -> "RPG Maker VX Ace"
    null -> "RPG Maker XP/VX/VX Ace"
}

/**
 * 游戏页与游戏盒展示的引擎名称：RGSS 游戏按扫描到的版本显示
 * `RPG Maker XP` / `RPG Maker VX` / `RPG Maker VX Ace`，其余引擎保持 [EngineType.displayName]。
 */
@Composable
fun gameEngineDisplayName(game: ScanGame): String = when (game.engine) {
    EngineType.UNKNOWN -> stringResource(R.string.engine_name_unknown)
    EngineType.NINTENDO_SWITCH -> stringResource(R.string.engine_name_switch)
    EngineType.RUNTIME_MODULE -> stringResource(R.string.engine_name_runtime_module)
    EngineType.MKXP_Z, EngineType.RPGMAKER -> rgssVersionDisplayName(game.rgssVersionHint())
    else -> game.engine.displayName
}
