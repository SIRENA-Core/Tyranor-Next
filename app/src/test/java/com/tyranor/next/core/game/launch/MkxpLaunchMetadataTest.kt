package com.tyranor.next.core.game.launch

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.mkxp.MkxpRgssVersion
import com.tyranor.next.core.game.model.ScanGame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 旧 JoiPlay RPGM 记录里的子类型别名/启动目标后缀 → 内置 mkxp-z 的 RGSS 模式提示。
 *
 * 迁移自已删除的 `RpgMakerExternalEngineModuleTest`：`internal.rpgmxp` / `internal.rpgmvx` /
 * `internal.rpgmvxace` 与 `.rgssad` / `.rgss2a` / `.rgss3a` 仅作为识别提示，最终模式仍由
 * `MkxpRgssMode` 对照 `Game.ini` 校验（冲突不猜测）。
 */
class MkxpLaunchMetadataTest {

    private fun game(alias: String?, target: String = "[游戏目录]") = ScanGame(
        title = "测试 RPGM",
        uri = "content://com.android.externalstorage.documents/tree/primary%3AGames%2FRPGM",
        engine = EngineType.RPGMAKER,
        launchTarget = target,
        externalModuleAlias = alias,
    )

    @Test
    fun legacyExternalAliasIsDisplayMetadataNotALaunchHint() {
        // 旧外置别名可能过期（旧 JoiPlay 误判、游戏打过补丁），不能把有效 Game.ini 变成永久冲突；
        // 启动模式以 Game.ini 的 [Game] Scripts 为准，别名只作展示元数据保留。
        assertNull(EngineLauncher.mkxpMetadataHint(game("internal.rpgmxp")))
        assertNull(EngineLauncher.mkxpMetadataHint(game("internal.rpgmvx")))
        assertNull(EngineLauncher.mkxpMetadataHint(game("internal.rpgmvxace")))
        assertNull(EngineLauncher.mkxpMetadataHint(game(" External.RPGMVXAce ")))
    }

    @Test
    fun launchTargetArchiveSuffixIsTheOnlyHint() {
        assertNull(EngineLauncher.mkxpMetadataHint(game(null)))
        assertNull(EngineLauncher.mkxpMetadataHint(game("internal.mkxp-z")))
        assertEquals(MkxpRgssVersion.RGSS1, EngineLauncher.mkxpMetadataHint(game(null, "Game.rgssad")))
        assertEquals(MkxpRgssVersion.RGSS2, EngineLauncher.mkxpMetadataHint(game(null, "Game.rgss2a")))
        assertEquals(MkxpRgssVersion.RGSS3, EngineLauncher.mkxpMetadataHint(game(null, "Game.rgss3a")))
    }
}
