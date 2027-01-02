package com.tyranor.next.core.game.scan

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.external.ExternalEngineModuleRegistry
import com.tyranor.next.core.engine.legacyRgssType
import com.tyranor.next.core.engine.parseStoredEngineType
import com.tyranor.next.core.game.model.GameFilterOptions
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.model.filterGames
import com.tyranor.next.core.game.storage.GameEntity
import com.tyranor.next.core.game.storage.LegacyGameLibraryImportPlan
import com.tyranor.next.core.game.storage.LegacyRgssStorageMigration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 第 5 项旧 RGSS 记录兼容回归：
 * - 旧枚举名 `RPGMAKER` 统一经 [legacyRgssType] / [parseStoredEngineType] 解码为 [EngineType.MKXP_Z]；
 * - 旧库行（GameEntity）、旧备份行式记录（GameRecordCodec）、旧库导入（LegacyGameLibraryImportPlan）
 *   与 Intent 传递都保留 URI、标题、封面、分组/标签排序键、收藏/快捷启动、最近打开、时长字段与单游戏别名提示；
 * - 未知引擎名仍回落 UNKNOWN；
 * - 旧别名（internal.rpgmxp/rpgmvx/rpgmvxace/mkxp-z）保留为元数据提示，不改写为其他引擎。
 */
class RgssLegacyRecordTest {

    private val legacyLine = listOf(
        "Fate/stay night", // 0 title
        "content://com.android.externalstorage.documents/tree/primary%3AGames%2FFSN", // 1 uri
        "RPGMAKER", // 2 engine (旧值)
        "Game.rgssad", // 3 launchTarget
        "file:///storage/emulated/0/Games/FSN/cover.jpg", // 4 coverUri
        "v7", // 5 vndbId
        "Fate/stay night [Realta Nua]", // 6 metadataTitle
        "Game.rgssad", // 7 launchFile
        "1725000000000", // 8 openTime
        "local", // 9 coverSource
        "internal.rpgmxp", // 10 externalModuleAlias（旧别名元数据提示）
        "", // 11 detectedRenpyVersion
        "", // 12 runtimeModulePackage
        "4154", // 13 bangumiId
        "hkn-77", // 14 hikarinagiId
        "207379", // 15 nextmoeId
    ).joinToString("\u0001")

    @Test
    fun legacyEngineNameDecodesToMkxpZ() {
        assertEquals(EngineType.MKXP_Z, legacyRgssType("RPGMAKER"))
        assertEquals(EngineType.MKXP_Z, parseStoredEngineType("RPGMAKER"))
        assertEquals(EngineType.MKXP_Z, parseStoredEngineType("MKXP_Z"))
        // 其他字符串沿用原解码逻辑；未知值仍回落 UNKNOWN。
        assertEquals(EngineType.KIRIKIRI, parseStoredEngineType("KIRIKIRI"))
        assertEquals(EngineType.UNKNOWN, parseStoredEngineType("NOT_AN_ENGINE"))
        assertEquals(EngineType.UNKNOWN, parseStoredEngineType(null))
        assertEquals(EngineType.UNKNOWN, parseStoredEngineType(""))
    }

    @Test
    fun gameRecordCodecDecodesLegacyRgssLineWithoutLosingMetadata() {
        val parsed = requireNotNull(GameRecordCodec.parseGame(legacyLine))

        assertEquals(EngineType.MKXP_Z, parsed.engine)
        assertEquals("Fate/stay night", parsed.title)
        assertEquals("content://com.android.externalstorage.documents/tree/primary%3AGames%2FFSN", parsed.uri)
        assertEquals("Game.rgssad", parsed.launchTarget)
        assertEquals("file:///storage/emulated/0/Games/FSN/cover.jpg", parsed.coverUri)
        assertEquals("local", parsed.coverSource)
        assertEquals("v7", parsed.vndbId)
        assertEquals("Fate/stay night [Realta Nua]", parsed.metadataTitle)
        assertEquals("Game.rgssad", parsed.launchFile)
        assertEquals(1_725_000_000_000L, parsed.openTime)
        assertEquals("4154", parsed.bangumiId)
        assertEquals("hkn-77", parsed.hikarinagiId)
        assertEquals("207379", parsed.nextmoeId)
        // 旧别名保留为元数据提示，不改写为其他引擎。
        assertEquals("internal.rpgmxp", parsed.externalModuleAlias)
    }

    @Test
    fun gameRecordCodecKeepsUnknownEngineAsUnknown() {
        val unknown = listOf("T", "/uri", "NOT_AN_ENGINE", "t").joinToString("\u0001")
        assertEquals(EngineType.UNKNOWN, requireNotNull(GameRecordCodec.parseGame(unknown)).engine)
    }

    @Test
    fun gameEntityToModelMapsLegacyRpgMakerToMkxpZAndKeepsAllColumns() {
        val entity = GameEntity(
            uri = "content://games/legacy_rgss",
            rootUri = "content://roots/main",
            title = "RPGXP 游戏",
            engine = "RPGMAKER",
            launchTarget = "Game.rgssad",
            launchFile = "Game.rgssad",
            coverUri = "file:///covers/xp.jpg",
            coverSource = "local",
            vndbId = "v7",
            bangumiId = "4154",
            hikarinagiId = "hkn-77",
            nextmoeId = "207379",
            metadataTitle = "RPGXP 游戏 [汉化]",
            externalModuleAlias = "internal.rpgmvxace",
            detectedRenpyVersion = null,
            detectedRgssVersion = null,
            runtimeModulePackage = null,
            lastOpenedAt = 1_725_000_000_000L,
            discoveredAt = 100L,
            updatedAt = 200L,
            sortTitle = "rpgxp 游戏",
            sortTag = "",
            customTitle = null,
            titleLanguage = null,
            legacyTitle = null,
            titleAliasKeys = null,
        )

        val model = entity.toModel()

        assertEquals(EngineType.MKXP_Z, model.engine)
        assertEquals(entity.uri, model.uri)
        assertEquals(entity.title, model.title)
        assertEquals(entity.launchTarget, model.launchTarget)
        assertEquals(entity.launchFile, model.launchFile)
        assertEquals(entity.coverUri, model.coverUri)
        assertEquals(entity.coverSource, model.coverSource)
        assertEquals(entity.vndbId, model.vndbId)
        assertEquals(entity.bangumiId, model.bangumiId)
        assertEquals(entity.hikarinagiId, model.hikarinagiId)
        assertEquals(entity.nextmoeId, model.nextmoeId)
        assertEquals(entity.metadataTitle, model.metadataTitle)
        assertEquals(entity.externalModuleAlias, model.externalModuleAlias)
        assertEquals(entity.lastOpenedAt, model.openTime)
        // 新写入统一使用 MKXP_Z，不再写旧名或外置别名。
        val written = GameEntity.from(model, discoveredAt = 100L, updatedAt = 300L, rootUri = entity.rootUri)
        assertEquals("MKXP_Z", written.engine)
        assertEquals("internal.rpgmvxace", written.externalModuleAlias)
    }

    @Test
    fun legacyImportPlanConvertsOldRecordsAndKeepsQuickLaunchAndRecent() {
        val roots = "content://roots/main"
        val recent = listOf("Fate/stay night", "content://com.android.externalstorage.documents/tree/primary%3AGames%2FFSN", "RPGMAKER", "", "", "", "", "", "1725000000000").joinToString("\u0001")
        val quick = listOf("Fate/stay night", "content://com.android.externalstorage.documents/tree/primary%3AGames%2FFSN", "RPGMAKER").joinToString("\u0001")

        val plan = LegacyGameLibraryImportPlan.build(
            rootsText = roots,
            gamesText = legacyLine,
            recentText = recent,
            quickText = quick,
            now = 1234L,
            isGameUnderRoot = { _, _ -> true },
        )

        val imported = plan.games.single()
        assertEquals("MKXP_Z", imported.engine)
        assertEquals(1_725_000_000_000L, imported.lastOpenedAt)
        assertEquals("Fate/stay night", imported.title)
        assertEquals("internal.rpgmxp", imported.externalModuleAlias)
        assertEquals("content://com.android.externalstorage.documents/tree/primary%3AGames%2FFSN", plan.quickLaunch.single().gameUri)
        assertEquals(EngineType.MKXP_Z, imported.toModel().engine)
    }

    @Test
    fun legacyAliasesStayMetadataHintsAndAreNotRewritten() {
        for (alias in LegacyRgssStorageMigration.LEGACY_ALIASES) {
            val line = listOf("T", "/games/t", "RPGMAKER", "Game.rgssad", "", "", "", "", "0", "", alias).joinToString("\u0001")
            val parsed = requireNotNull(GameRecordCodec.parseGame(line))
            assertEquals(EngineType.MKXP_Z, parsed.engine)
            assertEquals(alias, parsed.externalModuleAlias)
        }
        // 空别名与未知别名同样不猜测 XP，不写回其他引擎。
        val emptyAlias = listOf("T", "/games/t", "RPGMAKER", "Game.rgssad", "", "", "", "", "0", "", "").joinToString("\u0001")
        assertEquals(null, requireNotNull(GameRecordCodec.parseGame(emptyAlias)).externalModuleAlias)
        assertEquals(EngineType.MKXP_Z, requireNotNull(GameRecordCodec.parseGame(emptyAlias)).engine)
    }

    @Test
    fun rescanMergesLegacyRecordIntoMkxpZAndKeepsMetadata() {
        val saved = ScanGame(
            title = "Legacy RGSS",
            uri = "/games/legacy",
            engine = EngineType.RPGMAKER,
            launchTarget = "Game.rgssad",
            coverUri = "file:///covers/legacy.jpg",
            coverSource = "local",
            vndbId = "v7",
            openTime = 1234L,
            externalModuleAlias = "internal.rpgmxp",
        )
        val rescanned = ScanGame(
            title = "Legacy RGSS",
            uri = "/games/legacy",
            engine = EngineType.MKXP_Z,
            launchTarget = "Game.rgssad",
        )

        val merged = EngineScanner.mergeScannedGame(
            current = rescanned,
            saved = saved,
            allowedModules = emptySet(),
            discoverySucceeded = true,
        )

        assertEquals(EngineType.MKXP_Z, merged.engine)
        assertEquals("file:///covers/legacy.jpg", merged.coverUri)
        assertEquals("local", merged.coverSource)
        assertEquals("v7", merged.vndbId)
        assertEquals(1234L, merged.openTime)
        // 旧别名保留为元数据提示。
        assertEquals("internal.rpgmxp", merged.externalModuleAlias)
    }

    @Test
    fun mkxpZDoesNotDependOnExternalModuleOrPackage() {
        assertNull(ExternalEngineModuleRegistry.moduleForEngine(EngineType.MKXP_Z))
        assertFalse(ExternalEngineModuleRegistry.isExternalEngine(EngineType.MKXP_Z))
        // 新枚举是内置引擎：启动/时长支持且不显示外置文件存档入口。
        assertTrue(com.tyranor.next.core.game.playtime.GamePlaytimeRepository.supports(EngineType.MKXP_Z))
        assertTrue(com.tyranor.next.core.game.save.GameSaveManager.supportsFileSaves(EngineType.MKXP_Z, sdkInt = 36))
    }

    @Test
    fun storageMigrationIsIdempotentAndKeepsOtherEnginesAndRuntimeBindings() {
        val legacy = ScanGame(
            title = "Legacy",
            uri = "/games/legacy",
            engine = EngineType.RPGMAKER,
            launchTarget = "Game.rgssad",
            externalModuleAlias = "internal.rpgmvx",
        )
        val runtimeBound = ScanGame(
            title = "Runtime",
            uri = "/games/runtime",
            engine = EngineType.RUNTIME_MODULE,
            launchTarget = "",
            runtimeModulePackage = "com.tyranor.runtime.example",
        )
        val alreadyNew = legacy.copy(uri = "/games/new", engine = EngineType.MKXP_Z)

        val once = LegacyRgssStorageMigration.normalizeEngine(listOf(legacy, runtimeBound, alreadyNew))
        val twice = LegacyRgssStorageMigration.normalizeEngine(once)

        assertEquals(once, twice)
        assertEquals(EngineType.MKXP_Z, once[0].engine)
        assertEquals("internal.rpgmvx", once[0].externalModuleAlias)
        assertEquals(runtimeBound, once[1])
        assertEquals(alreadyNew, once[2])
        assertTrue(LegacyRgssStorageMigration.needsEngineMigration("RPGMAKER"))
        assertFalse(LegacyRgssStorageMigration.needsEngineMigration("MKXP_Z"))
        assertFalse(LegacyRgssStorageMigration.needsEngineMigration("RUNTIME_MODULE"))
    }

    @Test
    fun legacyEngineFilterValueNormalizesToMkxpZ() {
        assertEquals("MKXP_Z", GameFilterOptions.normalizeEngineFilter("RPGMAKER"))
        assertEquals("MKXP_Z", GameFilterOptions.normalizeEngineFilter(" MKXP_Z "))
        assertEquals("", GameFilterOptions.normalizeEngineFilter("REMOVED_ENGINE"))

        val oldGame = ScanGame(title = "Old", uri = "/g/old", engine = EngineType.MKXP_Z, launchTarget = "Game.rgssad")
        val other = oldGame.copy(title = "Other", uri = "/g/other", engine = EngineType.KIRIKIRI, launchTarget = "data.xp3")
        val filtered = filterGames(listOf(oldGame, other), GameFilterOptions.normalizeEngineFilter("RPGMAKER"), "all")
        assertEquals(listOf(oldGame), filtered)
    }

    @Test
    fun sameTitleDifferentDirectoriesRemainDistinctMkxpRecords() {
        val a = requireNotNull(
            GameRecordCodec.parseGame(
                listOf("同名游戏", "/games/a/game", "RPGMAKER", "Game.rgssad", "", "", "", "", "10", "", "internal.rpgmxp").joinToString("\u0001"),
            ),
        )
        val b = requireNotNull(
            GameRecordCodec.parseGame(
                listOf("同名游戏", "/games/b/game", "RPGMAKER", "Game.rgssad", "", "", "", "", "20", "", "internal.rpgmxp").joinToString("\u0001"),
            ),
        )

        assertNotNull(a.uri)
        assertTrue(a.uri != b.uri)
        assertEquals(EngineType.MKXP_Z, a.engine)
        assertEquals(EngineType.MKXP_Z, b.engine)
        assertEquals("同名游戏", a.title)
        assertEquals("同名游戏", b.title)
    }
}
