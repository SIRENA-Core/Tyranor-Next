package com.tyranor.next.core.game.model

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.mkxp.MkxpRgssVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 游戏页完整 RGSS 引擎名用的版本提示：优先扫描结果，再回退到启动目标后缀与旧别名。 */
class RgssVersionHintTest {

    private fun game(
        engine: EngineType = EngineType.MKXP_Z,
        target: String = "[游戏目录]",
        alias: String? = null,
        detected: MkxpRgssVersion? = null,
    ) = ScanGame("G", "/games/g", engine, target, externalModuleAlias = alias, detectedRgssVersion = detected)

    @Test
    fun detectedVersionWinsOverLaunchTargetAndAlias() {
        assertEquals(
            MkxpRgssVersion.RGSS3,
            game(target = "Game.rgssad", alias = "internal.rpgmxp", detected = MkxpRgssVersion.RGSS3).rgssVersionHint(),
        )
    }

    @Test
    fun fallsBackToLaunchTargetArchiveSuffix() {
        assertEquals(MkxpRgssVersion.RGSS1, game(target = "Game.rgssad").rgssVersionHint())
        assertEquals(MkxpRgssVersion.RGSS2, game(target = "Data/Game.rgss2a").rgssVersionHint())
        assertEquals(MkxpRgssVersion.RGSS3, game(target = "Game.rgss3a").rgssVersionHint())
    }

    @Test
    fun fallsBackToLegacyAliasAndReturnsNullWhenUnknown() {
        assertEquals(MkxpRgssVersion.RGSS1, game(alias = "internal.rpgmxp").rgssVersionHint())
        assertEquals(MkxpRgssVersion.RGSS2, game(alias = " Internal.RPGMVX ").rgssVersionHint())
        assertEquals(MkxpRgssVersion.RGSS3, game(engine = EngineType.RPGMAKER, alias = "internal.rpgmvxace").rgssVersionHint())
        assertNull(game().rgssVersionHint())
        assertNull(game(engine = EngineType.ONS, alias = "internal.rpgmxp").rgssVersionHint())
    }
}
