package com.tyranor.next.core.engine.builtin

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.core.engine.LaunchContract
import com.core.nativeplugin.NativeRuntimePack
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.launch.EngineLauncher
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.playtime.GamePlaytimeRuntime
import com.tyranor.next.core.game.storage.SystemNnnGameDirectory
import com.tyranor.next.core.settings.EngineSettingsResolver
import com.tyranor.next.core.settings.ResolvedEngineSettings
import com.tyranor.runtime.systemnnn.PlayerActivity
import java.io.File
import java.util.UUID
import java.util.concurrent.FutureTask
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the real SystemNNN launch Intent and migrated adapter contract without starting a host. */
@RunWith(AndroidJUnit4::class)
class BuiltinSystemNnnContractDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app: Context = instrumentation.targetContext
    private val root = File(app.cacheDir, "builtin-systemnnn-${UUID.randomUUID()}")

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    @Test
    fun systemNnnPlanUsesPlayerActivityWithRequiredRuntimePackAndIsMigrated() {
        val plan = requireNotNull(BuiltinEngineRegistry.resolve(EngineType.SYSTEMNNN))
        assertEquals(PlayerActivity::class.java, plan.activity)
        assertEquals(NativeRuntimePack.PACK_SYSTEMNNN, plan.pack)
        assertEquals("systemnnn", plan.pack)
        assertFalse(plan.optionalPack)
        assertNull(plan.discriminator)
        assertTrue(EngineType.SYSTEMNNN in BuiltinEngineRegistry.migrated)
        assertEquals(19, BuiltinEngineRegistry.migrated.size)
        assertEquals(
            BuiltinEngineRegistry.Identity(BuiltinEngineRegistry.Role.GAME, EngineType.SYSTEMNNN),
            BuiltinEngineRegistry.identify(PlayerActivity::class.java),
        )

        val game = game(EngineType.SYSTEMNNN)
        val settings = resolveSettings(game, root.path)
        assertEquals(
            listOf(BuiltinRuntimePack(NativeRuntimePack.PACK_SYSTEMNNN, optional = false)),
            BuiltinEngineRegistry.runtimePacks(EngineType.SYSTEMNNN, settings),
        )
    }

    @Test
    fun systemNnnIntentMatchesHostExtrasAndLegacySourceIdentity() {
        val gameDir = gameDir("systemnnn-intent")
        val game = fileGame(gameDir, title = "SystemNNN Fixture")
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.SYSTEMNNN)
        val base = resolveSettings(game, gameDir.absolutePath)
        val defaults = SystemNnnOptions(fullscreen = true, readingSize = 85, exeAnalysis = true, debugMode = false)

        assertEquals(gameDir, SystemNnnGameDirectory.resolve(game.uri))
        val intent = adapter.buildIntent(app, gameDir.absolutePath, game, base.with(defaults))
        assertSystemNnnIntent(intent, game, gameDir, defaults, sourceIdentity = gameDir.absolutePath)
    }

    @Test
    fun systemNnnOptionsPreserveExplicitValuesAndReadingSizeNormalization() {
        val gameDir = gameDir("systemnnn-options")
        val game = fileGame(gameDir)
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.SYSTEMNNN)
        val base = resolveSettings(game, gameDir.absolutePath)

        for (options in listOf(
            SystemNnnOptions(fullscreen = false, readingSize = 60, exeAnalysis = false, debugMode = true),
            SystemNnnOptions(fullscreen = true, readingSize = 100, exeAnalysis = false, debugMode = true),
            SystemNnnOptions(fullscreen = false, readingSize = 115, exeAnalysis = true, debugMode = false),
        )) {
            val intent = adapter.buildIntent(app, gameDir.absolutePath, game, base.with(options))
            assertSystemNnnIntent(intent, game, gameDir, options, sourceIdentity = gameDir.absolutePath)
        }

        val normalized = adapter.buildIntent(
            app,
            gameDir.absolutePath,
            game,
            base.with(SystemNnnOptions(fullscreen = true, readingSize = 86, exeAnalysis = true, debugMode = false)),
        )
        val normalizedSize = normalized.extras?.get("systemnnn.reading_size")
        assertTrue("systemnnn.reading_size must be Int", normalizedSize is Int)
        assertEquals(85, normalizedSize)
    }

    @Test
    fun systemNnnIntentUsesRawPathIdentityAndOmitsUnresolvableSourceIdentity() {
        val gameDir = gameDir("systemnnn-identity")
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.SYSTEMNNN)
        val options = SystemNnnOptions(fullscreen = true, readingSize = 85, exeAnalysis = true, debugMode = false)

        val pathGame = ScanGame("Path Fixture", gameDir.absolutePath, EngineType.SYSTEMNNN, "fixture-target")
        assertEquals(gameDir, SystemNnnGameDirectory.resolve(pathGame.uri))
        val pathIntent = adapter.buildIntent(
            app,
            gameDir.absolutePath,
            pathGame,
            resolveSettings(pathGame, gameDir.absolutePath).with(options),
        )
        assertSystemNnnIntent(pathIntent, pathGame, gameDir, options, sourceIdentity = gameDir.absolutePath)

        for (uri in listOf(
            "content://builtin-fixture/SYSTEMNNN/${UUID.randomUUID()}",
            "relative/game",
            "https://example.invalid/game",
        )) {
            val unresolvedGame = ScanGame("Unresolved Fixture", uri, EngineType.SYSTEMNNN, "fixture-target")
            assertNull(SystemNnnGameDirectory.resolve(uri))
            val intent = adapter.buildIntent(
                app,
                gameDir.absolutePath,
                unresolvedGame,
                resolveSettings(unresolvedGame, gameDir.absolutePath).with(options),
            )
            assertSystemNnnIntent(intent, unresolvedGame, gameDir, options, sourceIdentity = null)
        }
    }

    @Test
    fun systemNnnDispatchIntentMatchesHostIdentityAndSharedPresentation() {
        val gameDir = gameDir("systemnnn-dispatch")
        val game = fileGame(gameDir, title = "Dispatch Fixture")
        val options = SystemNnnOptions(fullscreen = false, readingSize = 100, exeAnalysis = false, debugMode = true)
        val settings = resolveSettings(game, gameDir.absolutePath).with(options)
        val intent = BuiltinEngineRegistry.migrated.getValue(EngineType.SYSTEMNNN)
            .buildIntent(app, gameDir.absolutePath, game, settings)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        EngineLauncher.applyPlayerPresentation(app, game, intent)

        val component = ComponentName(app, PlayerActivity::class.java)
        assertEquals(component, intent.component)
        assertEquals(LaunchContract.RUNTIME_MODULE_ACTION, intent.action)
        val info = requireNotNull(intent.resolveActivityInfo(app.packageManager, 0))
        assertEquals(component.className, info.name)
        assertEquals(app.packageName + ":systemnnn", info.processName)
        assertFalse(info.exported)
        assertEquals(EngineType.SYSTEMNNN, playtimeIdentity(intent))

        val extras = requireNotNull(intent.extras)
        assertEquals(gameDir.canonicalPath, extras.getString(LaunchContract.RUNTIME_MODULE_FOLDER_PATH))
        assertEquals(game.uri, extras.getString(LaunchContract.ROOT_URI))
        assertEquals(game.title, extras.getString(LaunchContract.RUNTIME_MODULE_GAME_TITLE))
        assertTrue(extras.get(LaunchContract.RUNTIME_MODULE_PROTOCOL_VERSION) is Int)
        assertEquals(
            LaunchContract.RUNTIME_MODULE_VERSION,
            extras.getInt(LaunchContract.RUNTIME_MODULE_PROTOCOL_VERSION),
        )
        assertBooleanExtra(extras, "systemnnn.fullscreen", options.fullscreen)
        assertBooleanExtra(extras, "systemnnn.exe_analysis", options.exeAnalysis)
        assertBooleanExtra(extras, "systemnnn.debug_mode", options.debugMode)
        val readingSize = extras.get("systemnnn.reading_size")
        assertTrue("systemnnn.reading_size must be Int", readingSize is Int)
        assertEquals(options.readingSize, readingSize)
        assertEquals(gameDir.absolutePath, extras.getString(LaunchContract.RUNTIME_MODULE_SOURCE_IDENTITY_PATH))
        // Shared presentation extras are attached after the adapter's own keys.
        assertEquals(game.title, extras.getString(LaunchContract.GAMES_TITLE))
        assertTrue(extras.containsKey(LaunchContract.ORIENTATION))
        assertTrue(extras.containsKey(LaunchContract.UI_LANGUAGE_TAG))
        assertFalse(intent.hasExtra(LaunchContract.PATH))
        assertFalse(intent.hasExtra(LaunchContract.LAUNCH_MODE))
    }

    private fun assertSystemNnnIntent(
        intent: Intent,
        game: ScanGame,
        directory: File,
        options: SystemNnnOptions,
        sourceIdentity: String?,
    ) {
        val component = ComponentName(app, PlayerActivity::class.java)
        assertEquals(component, intent.component)
        assertEquals(LaunchContract.RUNTIME_MODULE_ACTION, intent.action)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_MULTIPLE_TASK != 0)

        val extras = requireNotNull(intent.extras)
        assertEquals(directory.canonicalPath, extras.getString(LaunchContract.RUNTIME_MODULE_FOLDER_PATH))
        assertEquals(game.uri, extras.getString(LaunchContract.ROOT_URI))
        assertEquals(game.title, extras.getString(LaunchContract.RUNTIME_MODULE_GAME_TITLE))
        assertTrue(extras.get(LaunchContract.RUNTIME_MODULE_PROTOCOL_VERSION) is Int)
        assertEquals(
            LaunchContract.RUNTIME_MODULE_VERSION,
            extras.getInt(LaunchContract.RUNTIME_MODULE_PROTOCOL_VERSION),
        )
        assertBooleanExtra(extras, "systemnnn.fullscreen", options.fullscreen)
        assertBooleanExtra(extras, "systemnnn.exe_analysis", options.exeAnalysis)
        assertBooleanExtra(extras, "systemnnn.debug_mode", options.debugMode)
        val readingSize = extras.get("systemnnn.reading_size")
        assertTrue("systemnnn.reading_size must be Int", readingSize is Int)
        assertEquals(options.readingSize, readingSize)

        val expectedKeys = buildSet {
            add(LaunchContract.RUNTIME_MODULE_FOLDER_PATH)
            add(LaunchContract.ROOT_URI)
            add(LaunchContract.RUNTIME_MODULE_GAME_TITLE)
            add(LaunchContract.RUNTIME_MODULE_PROTOCOL_VERSION)
            add("systemnnn.fullscreen")
            add("systemnnn.reading_size")
            add("systemnnn.exe_analysis")
            add("systemnnn.debug_mode")
            if (sourceIdentity != null) add(LaunchContract.RUNTIME_MODULE_SOURCE_IDENTITY_PATH)
        }
        assertEquals(expectedKeys, extras.keySet())
        if (sourceIdentity == null) {
            assertFalse(intent.hasExtra(LaunchContract.RUNTIME_MODULE_SOURCE_IDENTITY_PATH))
        } else {
            assertEquals(sourceIdentity, intent.getStringExtra(LaunchContract.RUNTIME_MODULE_SOURCE_IDENTITY_PATH))
        }
        for (key in listOf(
            LaunchContract.PATH,
            LaunchContract.GAME_PATH,
            LaunchContract.PROJECT_ROOT,
            LaunchContract.GAME_DIR,
            LaunchContract.LAUNCH_TARGET,
            LaunchContract.LAUNCH_MODE,
            LaunchContract.TYPE,
            LaunchContract.CMVS_LAUNCH_TOKEN,
            LaunchContract.ETHORNELL_DISPATCH_TOKEN,
            LaunchContract.PLAYTIME_SESSION_ID,
            LaunchContract.DIAGNOSTIC_ENGINE,
            LaunchContract.UI_LANGUAGE_TAG,
            LaunchContract.DARK_MODE,
        )) {
            assertFalse("unexpected extra $key", intent.hasExtra(key))
        }
    }

    private fun assertBooleanExtra(extras: Bundle, key: String, expected: Boolean) {
        val actual = extras.get(key)
        assertTrue("$key must be Boolean", actual is Boolean)
        assertEquals(key, expected, actual)
    }

    private fun playtimeIdentity(intent: Intent): EngineType? {
        val method = GamePlaytimeRuntime::class.java.getDeclaredMethod("hostIdentity", Activity::class.java)
            .apply { isAccessible = true }
        // Construct on the main thread without attaching the Activity or calling onCreate.
        val result = FutureTask<EngineType?> {
            val cls = app.classLoader.loadClass(requireNotNull(intent.component).className)
            val host = cls.asSubclass(Activity::class.java).getConstructor().newInstance()
            host.intent = intent
            method.invoke(GamePlaytimeRuntime, host) as EngineType?
        }
        instrumentation.runOnMainSync(result)
        return result.get()
    }

    private fun ResolvedEngineSettings.with(options: SystemNnnOptions): ResolvedEngineSettings = copy(
        systemNnnFullscreen = options.fullscreen,
        systemNnnReadingSize = options.readingSize,
        systemNnnExeAnalysis = options.exeAnalysis,
        systemNnnDebugMode = options.debugMode,
    )

    private fun gameDir(name: String): File = File(root, "$name-${UUID.randomUUID()}").apply {
        check(mkdirs() || isDirectory) { "fixture directory was not created" }
        val spt = File(this, "spt").apply { check(mkdirs() || isDirectory) { "fixture marker folder was not created" } }
        File(spt, "sys.spt").writeBytes(byteArrayOf())
    }

    private fun fileGame(gameDir: File, title: String = "Fixture") = ScanGame(
        title = title,
        uri = Uri.fromFile(gameDir).toString(),
        engine = EngineType.SYSTEMNNN,
        launchTarget = "fixture-target",
    )

    private fun game(engine: EngineType) = ScanGame(
        title = "Fixture",
        uri = "content://builtin-fixture/${engine.name}/${UUID.randomUUID()}",
        engine = engine,
        launchTarget = "fixture-target",
    )

    private fun resolveSettings(game: ScanGame, path: String) =
        EngineSettingsResolver.resolve(app, game, path)

    private data class SystemNnnOptions(
        val fullscreen: Boolean,
        val readingSize: Int,
        val exeAnalysis: Boolean,
        val debugMode: Boolean,
    )
}
