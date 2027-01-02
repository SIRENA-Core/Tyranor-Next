package com.tyranor.next.core.engine.builtin

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.core.cmvs.CmvsActivity
import com.core.engine.LaunchContract
import com.core.nativeplugin.NativeRuntimePack
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.launch.CmvsLaunchFiles
import com.tyranor.next.core.game.launch.CmvsPreflight
import com.tyranor.next.core.game.launch.LaunchResult
import com.tyranor.next.core.game.model.CmvsPaths
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.settings.EngineSettingsResolver
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the real CMVS launch Intent and preparation without starting a host. */
@RunWith(AndroidJUnit4::class)
class BuiltinCmvsContractDeviceTest {
    private val app: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(app.cacheDir, "builtin-cmvs-${UUID.randomUUID()}")

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    @Test
    fun cmvsPlanUsesCmvsActivityWithRequiredRuntimePackAndIsMigrated() {
        val plan = requireNotNull(BuiltinEngineRegistry.resolve(EngineType.CMVS))
        assertEquals(CmvsActivity::class.java, plan.activity)
        assertEquals(NativeRuntimePack.PACK_CMVS, plan.pack)
        assertFalse(plan.optionalPack)
        assertNull(plan.discriminator)
        assertTrue(EngineType.CMVS in BuiltinEngineRegistry.migrated)
        assertEquals(21, BuiltinEngineRegistry.migrated.size)

        val game = game(EngineType.CMVS)
        val settings = resolveSettings(game, root.path)
        assertEquals(
            listOf(BuiltinRuntimePack(NativeRuntimePack.PACK_CMVS, optional = false)),
            BuiltinEngineRegistry.runtimePacks(EngineType.CMVS, settings),
        )
    }

    @Test
    fun cmvsIntentCarriesVerbatimPathAliasesIdentityAndModeOnly() {
        val path = "${root.absolutePath}/cmvs-intent-${UUID.randomUUID()}/"
        val game = game(EngineType.CMVS)
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.CMVS)
        val intent = adapter.buildIntent(app, path, game, resolveSettings(game, path))

        assertEquals(ComponentName(app, CmvsActivity::class.java), intent.component)
        for (key in listOf(
            LaunchContract.PATH,
            LaunchContract.GAME_PATH,
            LaunchContract.PROJECT_ROOT,
            LaunchContract.GAME_DIR,
        )) {
            assertEquals(key, path, intent.getStringExtra(key))
        }
        assertEquals(game.uri, intent.getStringExtra(LaunchContract.ROOT_URI))
        assertEquals(game.launchTarget, intent.getStringExtra(LaunchContract.LAUNCH_TARGET))
        assertEquals(LaunchContract.LAUNCH_MODE_CMVS, intent.getStringExtra(LaunchContract.LAUNCH_MODE))
        assertEquals(
            setOf(
                LaunchContract.PATH,
                LaunchContract.GAME_PATH,
                LaunchContract.PROJECT_ROOT,
                LaunchContract.GAME_DIR,
                LaunchContract.ROOT_URI,
                LaunchContract.LAUNCH_TARGET,
                LaunchContract.LAUNCH_MODE,
            ),
            intent.extras?.keySet().orEmpty(),
        )
        assertFalse(intent.hasExtra(LaunchContract.CMVS_LAUNCH_TOKEN))
        assertFalse(intent.hasExtra(LaunchContract.ETHORNELL_DISPATCH_TOKEN))
    }

    @Test
    fun cmvsPrepareLaunchRejectsInvalidLayoutAndUnwritableFontDirectory() = runBlocking {
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.CMVS)
        val context = isolatedContext(dir("cmvs-files"))

        val emptyDir = dir("cmvs-empty")
        val layoutInvalidGame = game(EngineType.CMVS)
        val layoutInvalid = adapter.prepareLaunch(
            context,
            layoutInvalidGame,
            emptyDir.absolutePath,
            resolveSettings(layoutInvalidGame, emptyDir.absolutePath).copy(cmvsFontOverride = ""),
        )
        assertEquals(LaunchResult.Failure.CmvsGameLayoutInvalid, layoutInvalid.failure)
        assertNull(layoutInvalid.dispatchToken)

        val layoutDir = layoutFixture("cmvs-missing-font")
        val fontGame = game(EngineType.CMVS)
        val fontSettings = resolveSettings(fontGame, layoutDir.absolutePath).copy(
            cmvsFontOverride = "",
            cmvsFontFace = 0,
        )
        val blocked = dir("blocked")
        File(blocked, "fonts").writeText("not a directory")
        val missingFont = adapter.prepareLaunch(isolatedContext(blocked), fontGame, layoutDir.absolutePath, fontSettings)
        assertEquals(LaunchResult.Failure.CmvsFontUnavailable, missingFont.failure)
        assertNull(missingFont.dispatchToken)
        assertFalse(File(blocked, "launch.cfg").exists())
    }

    @Test
    fun loosePreflightRequiresAsciiKeyMainScriptAndUniqueStart() {
        val files = dir("loose-files")
        val context = isolatedContext(files)
        val font = fontFile(files)
        val game = game(EngineType.CMVS)
        val layout = dir("loose-game")
        val code = layout.resolve("data/code").apply { check(mkdirs()) }
        code.resolve("start.ps3").writeText("PS2A")
        val main = code.resolve("main.ps3").apply { writeText("fixture") }
        val key = layout.resolve("key.cfg")
        fun preflight() = CmvsPreflight.check(context, game, layout, font.path, 0)

        assertEquals(LaunchResult.Failure.CmvsGameLayoutInvalid, preflight())
        key.writeBytes(byteArrayOf(-1))
        assertEquals(LaunchResult.Failure.CmvsGameLayoutInvalid, preflight())
        key.writeText("fixture=1")
        if (app.packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL)) {
            assertNull(preflight())
        } else {
            assertEquals(LaunchResult.Failure.CmvsVulkanUnavailable, preflight())
        }

        assertTrue(main.delete())
        assertEquals(LaunchResult.Failure.CmvsGameLayoutInvalid, preflight())
        main.writeText("fixture")
        val pack = layout.resolve("data/pack").apply { check(mkdirs()) }
        pack.resolve("script.cpz").writeText("fixture")
        pack.resolve("start.pss").writeText("PSS0")
        assertEquals(LaunchResult.Failure.CmvsGameLayoutInvalid, preflight())
    }

    @Test
    fun defaultFontIsReleasedAndWrittenWithFaceZero() = runBlocking {
        val files = dir("default-font")
        val context = isolatedContext(files)
        val layout = layoutFixture("default-layout")
        val game = game(EngineType.CMVS)
        val settings = resolveSettings(game, layout.path).copy(
            cmvsFontOverride = null, cmvsGlobalFont = "", cmvsFontFace = 7,
        )
        val result = BuiltinEngineRegistry.migrated.getValue(EngineType.CMVS)
            .prepareLaunch(context, game, layout.path, settings)
        val font = File(files, "fonts/cmvs-DroidSansFallback.ttf")
        assertTrue(font.isFile)
        val asset = app.assets.open("DroidSansFallback.ttf").use { it.readBytes() }
        assertTrue(asset.contentEquals(font.readBytes()))
        if (app.packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL)) {
            assertNull(result.failure)
            val lines = CmvsPaths.launchConfig(files).readLines()
            assertTrue("font=fonts/cmvs-DroidSansFallback.ttf" in lines)
            assertTrue("face=0" in lines)
        } else {
            assertEquals(LaunchResult.Failure.CmvsVulkanUnavailable, result.failure)
        }
        font.writeText("incomplete")
        assertEquals(font.canonicalPath, CmvsLaunchFiles.ensureFont(context, null, "", 0)?.path)
        assertTrue(asset.contentEquals(font.readBytes()))
    }

    @Test
    fun fontSelectionHonorsOverridesAndFallsBackWhenFilesDisappear() {
        val files = dir("font-priority")
        val context = isolatedContext(files)
        val global = fontFile(files)
        val local = File(global.parentFile, "local.ttf").apply { writeText("local") }
        fun selected(override: String?) = CmvsLaunchFiles.ensureFont(context, override, global.path, 0)?.path
        assertEquals(local.canonicalPath, selected(local.path))
        assertEquals(global.canonicalPath, selected(null))
        assertTrue(local.delete())
        assertEquals(global.canonicalPath, selected(local.path))
        val bundled = requireNotNull(selected(""))
        assertTrue(bundled.endsWith("/cmvs-DroidSansFallback.ttf"))
        assertTrue(global.delete())
        assertEquals(bundled, selected(local.path))
    }

    @Test
    fun cmvsPrepareLaunchIssuesFreshTokenAndWritesLaunchConfigWhenEligible() = runBlocking {
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.CMVS)
        val filesDir = dir("cmvs-files")
        val context = isolatedContext(filesDir)
        val gameDir = layoutFixture("cmvs-valid")
        val font = fontFile(filesDir)
        val game = game(EngineType.CMVS)
        val settings = resolveSettings(game, gameDir.absolutePath).copy(
            cmvsFontOverride = font.absolutePath,
            cmvsFontFace = 0,
            cmvsProfile = "fixture-profile",
        )

        if (!app.packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL)) {
            val unavailable = adapter.prepareLaunch(context, game, gameDir.absolutePath, settings)
            assertEquals(LaunchResult.Failure.CmvsVulkanUnavailable, unavailable.failure)
            assertNull(unavailable.dispatchToken)
            assertFalse(File(filesDir, "launch.cfg").exists())
            return@runBlocking
        }

        val first = adapter.prepareLaunch(context, game, gameDir.absolutePath, settings)
        assertNull(first.failure)
        val firstToken = requireNotNull(first.dispatchToken)
        assertTrue(firstToken.isNotBlank())
        val config = File(filesDir, "launch.cfg")
        assertTrue(config.isFile)
        val expectedUser = CmvsPaths.userDataDir(filesDir, game.uri).absoluteFile.absolutePath
        assertEquals(
            listOf(
                "game=${gameDir.absolutePath}",
                "user=$expectedUser",
                "font=fonts/${font.name}",
                "face=0",
                "profile=fixture-profile",
                "token=$firstToken",
            ),
            config.readLines().filter { it.isNotEmpty() },
        )

        val second = adapter.prepareLaunch(context, game, gameDir.absolutePath, settings)
        assertNull(second.failure)
        val secondToken = requireNotNull(second.dispatchToken)
        assertTrue(secondToken.isNotBlank())
        assertTrue("each attempt must generate a fresh token", secondToken != firstToken)
        val secondConfig = config.readText()
        assertTrue(secondConfig.contains("token=$secondToken\n"))
        assertFalse(secondConfig.contains("token=$firstToken\n"))

        val rejectedProfile = adapter.prepareLaunch(
            context,
            game,
            gameDir.absolutePath,
            settings.copy(cmvsProfile = "invalid profile!"),
        )
        assertEquals(LaunchResult.Failure.CmvsLaunchConfigUnavailable, rejectedProfile.failure)
        assertNull(rejectedProfile.dispatchToken)
        assertTrue(config.readText().contains("token=$secondToken\n"))
    }

    private fun isolatedContext(filesDir: File): Context = object : ContextWrapper(app) {
        override fun getFilesDir(): File = filesDir
        override fun getSystemService(name: String): Any? =
            if (name == Context.ACTIVITY_SERVICE) null else super.getSystemService(name)
    }

    private fun layoutFixture(name: String): File = dir(name).apply {
        val pack = File(this, "data/pack").apply { check(mkdirs() || isDirectory) }
        File(pack, "script.cpz").writeBytes(ByteArray(0))
        File(pack, CmvsPaths.CVNS_START_SCRIPT).writeBytes(ByteArray(0))
    }

    private fun fontFile(filesDir: File): File =
        File(File(filesDir, "fonts").apply { check(mkdirs() || isDirectory) }, "fixture.ttf").apply {
            writeBytes(byteArrayOf(0, 1, 2, 3))
        }

    private fun dir(name: String): File = File(root, "$name-${UUID.randomUUID()}").apply {
        check(mkdirs() || isDirectory) { "fixture directory was not created" }
    }

    private fun game(engine: EngineType) = ScanGame(
        title = "Fixture",
        uri = "content://builtin-fixture/${engine.name}/${UUID.randomUUID()}",
        engine = engine,
        launchTarget = "fixture-target",
    )

    private fun resolveSettings(game: ScanGame, path: String) =
        EngineSettingsResolver.resolve(app, game, path)
}
