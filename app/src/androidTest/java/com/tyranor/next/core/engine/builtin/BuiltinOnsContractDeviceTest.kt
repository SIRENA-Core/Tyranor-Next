package com.tyranor.next.core.engine.builtin

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.core.engine.LaunchContract
import com.core.nativeplugin.NativeRuntimePack
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.graphics.GraphicsLaunchPolicy
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.settings.EngineSettingsResolver
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.GraphicsAnalyzerPosition
import com.tyranor.next.core.settings.GraphicsNode
import com.tyranor.next.core.settings.GraphicsSettings
import com.yuri.onscripter.ONScripter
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

/** Exercises the real ONScripter launch Intent and deferred save-dir preparation without starting a host. */
@RunWith(AndroidJUnit4::class)
class BuiltinOnsContractDeviceTest {
    private val app: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(app.cacheDir, "builtin-ons-${UUID.randomUUID()}")

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    @Test
    fun onsPlanUsesONScripterWithOptionalIjkRuntimePack() {
        val plan = requireNotNull(BuiltinEngineRegistry.resolve(EngineType.ONS))
        assertEquals(ONScripter::class.java, plan.activity)
        assertEquals(NativeRuntimePack.PACK_IJK, plan.pack)
        assertTrue(plan.optionalPack)
        assertNull(plan.discriminator)
        assertTrue(EngineType.ONS in BuiltinEngineRegistry.migrated)
        assertEquals(19, BuiltinEngineRegistry.migrated.size)

        val game = game(EngineType.ONS)
        val settings = resolveSettings(game, root.path)
        assertEquals(
            listOf(BuiltinRuntimePack(NativeRuntimePack.PACK_IJK, optional = true)),
            BuiltinEngineRegistry.runtimePacks(EngineType.ONS, settings),
        )
    }

    @Test
    fun onsArgsMatchLegacyOrderingForDefaultAndTrailingSlashPaths() {
        val fixture = dir("ons-args")
        val path = fixture.absolutePath
        val slashPath = "$path/"
        val game = game(EngineType.ONS)
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.ONS)
        val saveDir = File(path, "save")

        val defaults = adapter.buildIntent(app, path, game, resolveSettings(game, path).copy(ons = ons()))
        assertEquals(
            listOf(
                "--root", path,
                "--font", "$path/default.ttf",
                "--fullscreen",
                "--enc:gbk",
                "--save-dir", saveDir.absolutePath,
            ),
            defaults.getStringArrayListExtra(LaunchContract.GAME_ARGS),
        )

        val trailing = adapter.buildIntent(app, slashPath, game, resolveSettings(game, path).copy(ons = ons()))
        val trailingArgs = requireNotNull(trailing.getStringArrayListExtra(LaunchContract.GAME_ARGS))
        assertEquals(
            listOf(
                "--root", slashPath,
                "--font", "$path/default.ttf",
                "--fullscreen",
                "--enc:gbk",
                "--save-dir", File(slashPath, "save").absolutePath,
            ),
            trailingArgs,
        )
        assertFalse(trailingArgs.any { it.contains("//default.ttf") })
        assertFalse(trailingArgs.contains("--no-video"))
        assertFalse(trailingArgs.contains("--sharpness"))
    }

    @Test
    fun onsArgsPreserveOptionsEncodingAndSharpnessRules() {
        val fixture = dir("ons-options")
        val path = fixture.absolutePath
        val game = game(EngineType.ONS)
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.ONS)
        val saveDir = File(path, "save")
        val base = resolveSettings(game, path)

        val stretch = adapter.buildIntent(app, path, game, base.copy(ons = ons(stretchFull = true)))
        val stretchArgs = requireNotNull(stretch.getStringArrayListExtra(LaunchContract.GAME_ARGS))
        assertEquals("--fullscreen2", stretchArgs[stretchArgs.indexOf("--font") + 2])
        assertFalse(stretchArgs.contains("--fullscreen"))

        val combined = adapter.buildIntent(
            app,
            path,
            game,
            base.copy(
                ons = ons(
                    stretchFull = true,
                    disableVideo = true,
                    encoding = " UTF-8 ",
                    sharpness = true,
                    sharpnessValue = " 4.5 ",
                ),
            ),
        )
        assertEquals(
            listOf(
                "--root", path,
                "--font", "$path/default.ttf",
                "--fullscreen2",
                "--no-video",
                "--enc:utf8",
                "--save-dir", saveDir.absolutePath,
                "--sharpness", "4.5",
            ),
            combined.getStringArrayListExtra(LaunchContract.GAME_ARGS),
        )

        val encodingCases = mapOf(
            "utf-8" to "utf8",
            "UTF8" to "utf8",
            "SJIS" to "sjis",
            "shift-jis" to "sjis",
            "shift_jis" to "sjis",
            "gbk" to "gbk",
            "euc-jp" to "gbk",
            "" to "gbk",
        )
        for ((raw, expected) in encodingCases) {
            val args = requireNotNull(
                adapter.buildIntent(app, path, game, base.copy(ons = ons(encoding = raw)))
                    .getStringArrayListExtra(LaunchContract.GAME_ARGS),
            )
            assertEquals("encoding=[$raw]", "--enc:$expected", args.single { it.startsWith("--enc:") })
        }

        val invalidSharpness = adapter.buildIntent(
            app,
            path,
            game,
            base.copy(ons = ons(sharpness = true, sharpnessValue = "99")),
        )
        val invalidArgs = requireNotNull(invalidSharpness.getStringArrayListExtra(LaunchContract.GAME_ARGS))
        assertEquals(listOf("--sharpness", "2"), invalidArgs.takeLast(2))

        val sharpnessOff = adapter.buildIntent(
            app,
            path,
            game,
            base.copy(ons = ons(sharpness = false, sharpnessValue = "4.5")),
        )
        val offArgs = requireNotNull(sharpnessOff.getStringArrayListExtra(LaunchContract.GAME_ARGS))
        assertFalse(offArgs.contains("--sharpness"))
    }

    @Test
    fun onsIntentCarriesIdentityCutoutAndLaunchFamilyGraphicsExtras() {
        val fixture = dir("ons-extras")
        val path = fixture.absolutePath
        val game = game(EngineType.ONS)
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.ONS)
        val settings = resolveSettings(game, path).copy(
            siglusGraphics = siglusGraphics(),
            onsGraphics = onsGraphics(),
            ons = ons(scopedSaveDir = false, ignoreCutout = false),
        )
        val intent = adapter.buildIntent(app, path, game, settings)
        assertEquals(ComponentName(app, ONScripter::class.java), intent.component)
        assertEquals(Uri.fromFile(File(path)).toString(), intent.getStringExtra(LaunchContract.GAME_URI))
        assertEquals(path, intent.getStringExtra(LaunchContract.PATH))
        assertEquals(path, intent.getStringExtra(LaunchContract.GAME_PATH))
        assertEquals(game.uri, intent.getStringExtra(LaunchContract.ROOT_URI))
        assertEquals(game.launchTarget, intent.getStringExtra(LaunchContract.LAUNCH_TARGET))
        assertEquals(LaunchContract.LAUNCH_MODE_ONS, intent.getStringExtra(LaunchContract.LAUNCH_MODE))
        assertTrue(intent.hasExtra(LaunchContract.IGNORE_CUTOUT))
        assertFalse(intent.getBooleanExtra(LaunchContract.IGNORE_CUTOUT, true))
        val expectedGraphics = requireNotNull(
            GraphicsLaunchPolicy.launchedExtras(EngineType.ONS, settings.siglusGraphics, settings.onsGraphics),
        )
        assertGraphicsExtras(intent, expectedGraphics)

        val cutout = adapter.buildIntent(
            app,
            path,
            game,
            settings.copy(ons = ons(scopedSaveDir = false, ignoreCutout = true)),
        )
        assertTrue(cutout.hasExtra(LaunchContract.IGNORE_CUTOUT))
        assertTrue(cutout.getBooleanExtra(LaunchContract.IGNORE_CUTOUT, false))
    }

    @Test
    fun onsSaveDirIsCreatedOnlyAfterPresentation() = runBlocking {
        val fixture = dir("ons-save")
        val path = fixture.absolutePath
        val game = game(EngineType.ONS)
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.ONS)
        val base = resolveSettings(game, path)
        val scopedSettings = base.copy(ons = ons(scopedSaveDir = true))

        val external = File(root, "ons-external")
        val externalContext = contextWithExternal(external, File(root, "ons-unused-files"))
        val expectedScoped = File(File(external, "save"), File(path).name)
        assertFalse(expectedScoped.exists())
        val scopedRequest = adapter.buildDispatchIntent(externalContext, game, path, scopedSettings)
        val scopedIntent = requireNotNull(scopedRequest.intent)
        assertEquals(expectedScoped.absolutePath, saveDirArg(scopedIntent))
        assertFalse("dispatch build must not create the save directory", expectedScoped.exists())
        requireNotNull(scopedRequest.afterPresentation).invoke(externalContext)
        assertTrue(expectedScoped.isDirectory)

        val files = File(root, "ons-files")
        val fallbackContext = contextWithExternal(null, files)
        val expectedFallback = File(File(files, "save"), File(path).name)
        assertFalse(expectedFallback.exists())
        val fallbackRequest = adapter.buildDispatchIntent(fallbackContext, game, path, scopedSettings)
        val fallbackIntent = requireNotNull(fallbackRequest.intent)
        assertEquals(expectedFallback.absolutePath, saveDirArg(fallbackIntent))
        assertFalse(expectedFallback.exists())
        requireNotNull(fallbackRequest.afterPresentation).invoke(fallbackContext)
        assertTrue(expectedFallback.isDirectory)

        val trailingPath = "$path/"
        val trailingIntent = adapter.buildIntent(externalContext, trailingPath, game, scopedSettings)
        assertEquals(expectedScoped.absolutePath, saveDirArg(trailingIntent))
        assertEquals(
            listOf("--root", trailingPath, "--font", "$path/default.ttf"),
            requireNotNull(trailingIntent.getStringArrayListExtra(LaunchContract.GAME_ARGS)).take(4),
        )

        val gameRoot = dir("ons-game-save")
        val gamePath = gameRoot.absolutePath
        val gameSettings = base.copy(ons = ons(scopedSaveDir = false))
        val expectedGameSave = File(gameRoot, "save")
        assertFalse(expectedGameSave.exists())
        val gameRequest = adapter.buildDispatchIntent(app, game, gamePath, gameSettings)
        val gameIntent = requireNotNull(gameRequest.intent)
        assertEquals(expectedGameSave.absolutePath, saveDirArg(gameIntent))
        assertFalse(expectedGameSave.exists())
        requireNotNull(gameRequest.afterPresentation).invoke(app)
        assertTrue(expectedGameSave.isDirectory)

        val blockedRoot = dir("ons-blocked-save")
        val blockedSave = File(blockedRoot, "save").apply { writeText("blocked") }
        val blockedSettings = base.copy(ons = ons(scopedSaveDir = false))
        val blockedRequest = adapter.buildDispatchIntent(app, game, blockedRoot.absolutePath, blockedSettings)
        val blockedIntent = requireNotNull(blockedRequest.intent)
        assertEquals(blockedSave.absolutePath, saveDirArg(blockedIntent))
        requireNotNull(blockedRequest.afterPresentation).invoke(app)
        assertTrue(blockedSave.isFile)
    }

    @Test
    fun scopedStorageMayChangeBetweenRequestsButNotWithinOneDispatch() = runBlocking {
        val game = game(EngineType.ONS)
        val fixture = dir("ons-changing-storage")
        val settings = resolveSettings(game, fixture.path).copy(ons = ons(scopedSaveDir = true))
        val external = File(root, "external")
        val fallback = File(root, "internal")
        var lookups = 0
        val changingContext = object : ContextWrapper(app) {
            override fun getExternalFilesDir(type: String?): File? = if (lookups++ % 2 == 0) external else null
            override fun getFilesDir(): File = fallback
        }
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.ONS)
        val first = adapter.buildDispatchIntent(changingContext, game, fixture.path, settings)
        val second = adapter.buildDispatchIntent(changingContext, game, fixture.path, settings)
        val firstDir = File(external, "save/${fixture.name}")
        val secondDir = File(fallback, "save/${fixture.name}")
        assertEquals(firstDir.absolutePath, saveDirArg(requireNotNull(first.intent)))
        assertEquals(secondDir.absolutePath, saveDirArg(requireNotNull(second.intent)))
        assertFalse(firstDir.exists())
        assertFalse(secondDir.exists())

        requireNotNull(second.afterPresentation).invoke(changingContext)
        assertTrue(secondDir.isDirectory)
        assertFalse(firstDir.exists())
        requireNotNull(first.afterPresentation).invoke(changingContext)
        assertTrue(firstDir.isDirectory)
        assertEquals(2, lookups)
    }

    private fun ons(
        scopedSaveDir: Boolean = false,
        stretchFull: Boolean = false,
        ignoreCutout: Boolean = true,
        disableVideo: Boolean = false,
        sharpness: Boolean = false,
        sharpnessValue: String = "2",
        encoding: String = "gbk",
    ) = EngineSettingsStore.Ons(
        scopedSaveDir = scopedSaveDir,
        stretchFull = stretchFull,
        ignoreCutout = ignoreCutout,
        disableVideo = disableVideo,
        sharpness = sharpness,
        sharpnessValue = sharpnessValue,
        encoding = encoding,
    )

    private fun saveDirArg(intent: Intent): String {
        val args = requireNotNull(intent.getStringArrayListExtra(LaunchContract.GAME_ARGS))
        val index = args.indexOf("--save-dir")
        assertTrue("missing --save-dir in $args", index >= 0 && index + 1 < args.size)
        return args[index + 1]
    }

    private fun contextWithExternal(external: File?, files: File): Context = object : ContextWrapper(app) {
        override fun getExternalFilesDir(type: String?): File? = external
        override fun getFilesDir(): File = files
    }

    private fun siglusGraphics() = GraphicsSettings(
        enabled = true,
        chain = listOf(GraphicsNode("m"), GraphicsNode("lanczos")),
        analyzer = true,
        refreshIntervalMs = 500,
        analyzerPosition = GraphicsAnalyzerPosition.BOTTOM,
    )

    private fun onsGraphics() = GraphicsSettings(
        enabled = true,
        chain = listOf(GraphicsNode("s"), GraphicsNode("deblur", false)),
        analyzer = true,
        refreshIntervalMs = 1000,
        analyzerPosition = GraphicsAnalyzerPosition.TOP,
    )

    private fun assertGraphicsExtras(intent: Intent, expected: Map<String, Any>) {
        assertEquals(5, expected.size)
        for ((key, value) in expected) {
            assertTrue("missing graphics extra $key", intent.hasExtra(key))
            when (value) {
                is Boolean -> assertEquals(key, value, intent.getBooleanExtra(key, !value))
                is Int -> assertEquals(key, value, intent.getIntExtra(key, Int.MIN_VALUE))
                is String -> assertEquals(key, value, intent.getStringExtra(key))
                else -> error("Unsupported graphics extra type: ${value::class.java.name}")
            }
        }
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
