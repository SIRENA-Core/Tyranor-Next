package com.tyranor.next.core.engine.external

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.save.GameSaveManager
import com.tyranor.next.core.game.save.sync.migratesSavesOnExternalLaunch
import com.tyranor.next.core.game.save.sync.requiresExternalSaveExitConfirmation
import com.tyranor.next.core.game.save.sync.supportsManagedSave
import com.tyranor.next.core.game.scan.EngineScanner
import com.tyranor.next.core.game.scan.IkuraGameCatalog
import com.tyranor.next.core.net.HttpJsonResult
import com.tyranor.next.ui.settings.engineSettingsKindOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class IkuraExternalEngineModuleTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val module = IkuraExternalEngineModule

    @Test
    fun registersModuleWithHostContract() {
        assertSame(module, ExternalEngineModuleRegistry.moduleForEngine(EngineType.IKURAGDL))
        assertSame(module, ExternalEngineModuleRegistry.moduleForAlias(EngineScanner.IKURAGDL_MODULE_ALIAS))
        assertTrue(ExternalEngineModuleRegistry.isRegisteredPackage("com.tyranor.next.ikuragdl"))
        assertEquals("ikuragdl", module.id)
        assertEquals("com.tyranor.next.action.LAUNCH_IKURAGDL", module.action)
        assertEquals("com.tyranor.next.ikuragdl.IkuraLaunchActivity", IkuraHostContract.LAUNCH_ACTIVITY)
        assertEquals(1, IkuraHostContract.PROTOCOL_VERSION)
        assertNull(ExternalEngineLauncher.versionCodeError(1L, module))
        assertEquals(ExternalEngineErrorCode.PACKAGE_OUTDATED, ExternalEngineLauncher.versionCodeError(0L, module))
        assertNull(module.unsupportedSystemMessage(26))
        assertNull(engineSettingsKindOf(EngineType.IKURAGDL))
    }

    @Test
    fun missingReleaseOpensReleasesPageAndReportsNoUpdate() = runBlocking {
        val page = "https://github.com/SIRENA-Core/Tyranor-Next-IkuraGDL/releases"
        val target = ExternalModuleTarget(module)
        assertEquals(page, target.url(ExternalModuleAction.Install, sdk = 26))
        assertEquals(page, target.url(ExternalModuleAction.Update, sdk = 26))
        val release = ExternalEngineUpdateChecker.CachedRelease(module.distribution.source) { 0L }
        assertNull(release.check("0.1.0") { HttpJsonResult(404, null) })
    }

    @Test
    fun sendsOnlyFieldsTheHostReadsAndDropsUnknownTargets() {
        fun extras(target: String) = module.launchExtras(
            ExternalEngineLaunchRequest(ScanGame("加奈", "uri", EngineType.IKURAGDL, target), "/storage/emulated/0/加奈 "),
            "zh-CN",
            IkuraGameCatalog.BUILTIN,
        )
        val prefix = "com.tyranor.next.extra."
        val required = mapOf(
            "${prefix}ENGINE" to "ikuragdl",
            "${prefix}GAME_DIR" to "/storage/emulated/0/加奈 ",
            "${prefix}LOCALE" to "zh-CN",
        )
        assertEquals(required + ("${prefix}LAUNCH_TARGET" to "kana"), extras("kana"))
        assertEquals(required, extras("removed"))
        assertEquals(required, extras(EngineScanner.LAUNCH_TARGET_GAME_DIR))
    }

    @Test
    fun acceptsOnlyDirectoriesTheHostCanOpen() {
        for (good in listOf(
            "/storage/emulated/0/Games/加奈", "/storage/emulated/0/Games/kana ",
            "/storage/emulated/0/Android/data/com.tyranor.next.ikuragdl/files/kana",
        )) assertTrue(good, module.isValidGameDirectory(good))
        for (bad in listOf(
            "", "/", "games/kana", "content://x/tree/kana", "/storage/../kana", "/storage/./kana", "/storage/a\nb",
            "/storage/emulated/0/Android/data", "/storage/emulated/0/Android/data/other/files",
            "/storage/emulated/0/android/OBB/com.tyranor.next.ikuragdl",
        )) assertFalse(bad, module.isValidGameDirectory(bad))
    }

    @Test
    fun managesGameLocalSavesAndRequiresExitConfirmation() {
        val root = temporaryFolder.newFolder("kana").canonicalFile
        val location = GameSaveManager.ikuraSaveLocation(root) { it }
        assertEquals(root.resolve("savedata"), location.directory)
        assertTrue(location.available)
        assertFalse(root.resolve("savedata").exists())
        assertNull(GameSaveManager.ikuraSaveLocation(null) { it }.directory)
        assertTrue(supportsManagedSave(EngineType.IKURAGDL, 26))
        assertTrue(requiresExternalSaveExitConfirmation(EngineType.IKURAGDL, 26))
        assertFalse(migratesSavesOnExternalLaunch(EngineType.IKURAGDL))

        val zip = temporaryFolder.newFolder("zip")
        val saves = zip.resolve("savedata").apply { mkdir() }
        saves.resolve("KANA000").writeText("save")
        assertEquals(saves, GameSaveManager.unwrapOuterDirs(zip, EngineType.IKURAGDL))
    }
}
