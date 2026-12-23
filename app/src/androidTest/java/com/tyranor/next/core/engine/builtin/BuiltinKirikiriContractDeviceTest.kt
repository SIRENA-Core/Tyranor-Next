package com.tyranor.next.core.engine.builtin

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import bridge.KrSafMirror
import com.akira.tyranoemu.remote.Kirikiroid134
import com.akira.tyranoemu.remote.Kirikiroid139
import com.core.engine.KrkrStartupDialogPolicy
import com.core.engine.LaunchContract
import com.core.krkrwgpu3.KrkrWgpu3Activity
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.launch.LaunchResult
import com.tyranor.next.core.game.launch.MirrorPrepareStage
import com.tyranor.next.core.game.save.KrSaveDirectories
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.settings.EngineSettingsResolver
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.GraphicsAnalyzerPosition
import com.tyranor.next.core.settings.GraphicsFamily
import com.tyranor.next.core.settings.GraphicsNode
import com.tyranor.next.core.settings.GraphicsSettings
import com.tyranor.next.core.settings.ResolvedEngineSettings
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the real KIRIKIRI launch Intents and preparation without starting a host or native code. */
@RunWith(AndroidJUnit4::class)
class BuiltinKirikiriContractDeviceTest {
    private val app: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(app.cacheDir, "builtin-kirikiri-${UUID.randomUUID()}")

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    @Test
    fun kirikiriPlansUseExpectedHostsProcessesIdentityAndPack() {
        assertTrue(EngineType.KIRIKIRI in BuiltinEngineRegistry.migrated)
        assertTrue(BuiltinEngineRegistry.migrated.getValue(EngineType.KIRIKIRI) is KirikiriAdapter)
        assertEquals(19, BuiltinEngineRegistry.migrated.size)

        val defaultPlan = requireNotNull(BuiltinEngineRegistry.resolve(EngineType.KIRIKIRI))
        assertEquals(Kirikiroid139::class.java, defaultPlan.activity)
        assertNull(defaultPlan.pack)
        assertFalse(defaultPlan.optionalPack)
        assertNull(defaultPlan.discriminator)
        assertHost(defaultPlan, ":kirikiri2")

        val v134 = requireNotNull(BuiltinEngineRegistry.resolve(EngineType.KIRIKIRI, EngineSettingsStore.KR_134))
        assertEquals(Kirikiroid134::class.java, v134.activity)
        assertNull(v134.pack)
        assertFalse(v134.optionalPack)
        assertHost(v134, ":kirikiri2")

        for (version in listOf("1.3.9", "auto", "unknown")) {
            val plan = requireNotNull(BuiltinEngineRegistry.resolve(EngineType.KIRIKIRI, version)) { version }
            assertEquals(version, Kirikiroid139::class.java, plan.activity)
            assertNull(version, plan.pack)
            assertHost(plan, ":kirikiri2")
        }

        val wgpu3 = requireNotNull(
            BuiltinEngineRegistry.resolve(EngineType.KIRIKIRI, EngineSettingsStore.KERNEL_KRKRWGPU3),
        )
        assertEquals(KrkrWgpu3Activity::class.java, wgpu3.activity)
        assertEquals("krkrwgpu3", wgpu3.pack)
        assertFalse(wgpu3.optionalPack)
        assertNull(wgpu3.discriminator)
        assertHost(wgpu3, ":krkrwgpu3")

        val fixtureRoot = dir("pack")
        val game = game("content://builtin-fixture/kirikiri/${UUID.randomUUID()}")
        val path = File(fixtureRoot, "game").path
        val settings = settingsFor(game, path)
        assertEquals(
            emptyList<BuiltinRuntimePack>(),
            BuiltinEngineRegistry.runtimePacks(
                EngineType.KIRIKIRI,
                settings.copy(krKernel = EngineSettingsStore.KERNEL_KIRIKIRI2),
            ),
        )
        assertEquals(
            emptyList<BuiltinRuntimePack>(),
            BuiltinEngineRegistry.runtimePacks(
                EngineType.KIRIKIRI,
                settings.copy(krKernel = EngineSettingsStore.KR_AUTO),
            ),
        )
        assertEquals(
            listOf(BuiltinRuntimePack("krkrwgpu3", optional = false)),
            BuiltinEngineRegistry.runtimePacks(
                EngineType.KIRIKIRI,
                settings.copy(
                    krKernel = EngineSettingsStore.KERNEL_KRKRWGPU3,
                    krEngineVersion = EngineSettingsStore.KR_134,
                ),
            ),
        )
    }

    @Test
    fun krkrwgpu3BuildAndDispatchIntentsShareArgsAndPrivateSavePaths() = runBlocking {
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.KIRIKIRI)
        val fixtureRoot = dir("wgpu3")
        val context = isolated(fixtureRoot)
        val gameDir = File(fixtureRoot, "game").apply { mkdirs() }
        File(gameDir, "data.xp3").writeBytes(byteArrayOf())
        val path = gameDir.absolutePath
        val game = game("content://builtin-fixture/krkrwgpu3/${UUID.randomUUID()}")
        val entry = File(gameDir, "data.xp3").absolutePath
        val settings = settingsFor(game, path).copy(
            krKernel = EngineSettingsStore.KERNEL_KRKRWGPU3,
            krEngineVersion = EngineSettingsStore.KR_134,
            krRenderer = EngineSettingsStore.RENDERER_SOFTWARE,
            krScopedSaveDir = false,
            krSkipStartupDialogs = true,
            krGraphics = GraphicsSettings(
                enabled = true,
                chain = listOf(GraphicsNode("s")),
                analyzer = true,
                analyzerPosition = GraphicsAnalyzerPosition.BOTTOM,
            ),
        )

        val prepared = adapter.prepareLaunch(context, game, path, settings)
        assertNull(prepared.failure)
        assertNull(prepared.krSafMirror)
        val saveDir = File(gameDir, "savedata")
        assertTrue("unscoped krkrwgpu3 save dir must be created", saveDir.isDirectory)

        val syncIntent = adapter.buildIntent(context, path, game, settings)
        val dispatched = adapter.buildDispatchIntent(context, game, path, settings, null, prepared)
        assertNull(dispatched.failure)
        val dispatchIntent = requireNotNull(dispatched.intent)
        for (intent in listOf(syncIntent, dispatchIntent)) {
            assertKrkrWgpu3Intent(
                intent = intent,
                context = context,
                game = game,
                path = path,
                entry = entry,
                saveDir = saveDir,
                skipStartupDialogs = true,
            )
        }

        // Scoped save directory lives under the shared game identity; renderer falls back to wgpu.
        val scopedSettings = settings.copy(
            krRenderer = "vulkan",
            krScopedSaveDir = true,
            krSkipStartupDialogs = false,
        )
        val scopedPrepared = adapter.prepareLaunch(context, game, path, scopedSettings)
        assertNull(scopedPrepared.failure)
        val scopedSync = adapter.buildIntent(context, path, game, scopedSettings)
        val scopedDispatched = adapter.buildDispatchIntent(context, game, path, scopedSettings, null, scopedPrepared)
        assertNull(scopedDispatched.failure)
        val expectedScoped = KrSaveDirectories.scoped(context.filesDir, game.uri)
        assertTrue("scoped krkrwgpu3 save dir must be created", expectedScoped.isDirectory)
        for (intent in listOf(scopedSync, requireNotNull(scopedDispatched.intent))) {
            assertEquals(ComponentName(app, KrkrWgpu3Activity::class.java), intent.component)
            val extras = requireNotNull(intent.extras)
            assertEquals(
                listOf(entry, "-render=wgpu", "-savedir=${expectedScoped.absolutePath}"),
                extras.getStringArrayList(LaunchContract.GAME_ARGS),
            )
            assertEquals(path, extras.getString(LaunchContract.PATH))
            assertEquals(path, extras.getString(LaunchContract.PROJECT_ROOT))
            assertFalse(extras.containsKey(LaunchContract.SCOPED_SAVE_DIR))
            assertBooleanExtra(extras, KrkrStartupDialogPolicy.EXTRA_ENABLED, false)
        }
    }

    @Test
    fun kirikiroid134DispatchInjectsAllExtrasAndGeneratesPrivateOverlays() {
        runBlocking {
            val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.KIRIKIRI)
            val fixtureRoot = dir("kr134")
            val context = isolated(fixtureRoot)
            val gameDir = File(fixtureRoot, "game").apply { mkdirs() }
            File(gameDir, "data.xp3").writeBytes(byteArrayOf())
            File(gameDir, "patch.tjs").writeText("System.setArgument(\"-fixture\",\"keep\");\n")
            File(gameDir, "ds.ini").writeText("Language=english\nKeep=1\n")
            File(gameDir, "FBFSteamPlugin.dll").writeBytes(byteArrayOf())
            val path = gameDir.absolutePath
            val game = game("content://builtin-fixture/kr134/${UUID.randomUUID()}")
            val settings = settingsFor(game, path).copy(
                krKernel = EngineSettingsStore.KERNEL_KIRIKIRI2,
                krEngineVersion = EngineSettingsStore.KR_134,
                krScopedSaveDir = false,
                krSkipStartupDialogs = true,
                krDefaultFont = "/fixture/font.ttf",
                krForceDefaultFont = true,
                krDefaultFontGameScope = true,
                krForceFontGameScope = true,
                krGlobalDefaultFont = "/global/font.ttf",
                krGlobalForceFont = true,
                krPatchOverlayMode = EngineSettingsStore.KR_PATCH_OVERLAY_AUTO,
                krGraphics = GraphicsSettings(
                    enabled = true,
                    chain = listOf(GraphicsNode("s")),
                    analyzer = true,
                    analyzerPosition = GraphicsAnalyzerPosition.BOTTOM,
                ),
            )

            val prepared = adapter.prepareLaunch(context, game, path, settings)
            assertNull(prepared.failure)
            assertNull(prepared.krSafMirror)
            val saveDir = File(gameDir, "savedata")
            assertTrue(saveDir.isDirectory)

            val dispatched = adapter.buildDispatchIntent(context, game, path, settings, null, prepared)
            assertNull(dispatched.failure)
            val intent = requireNotNull(dispatched.intent)
            assertEquals(ComponentName(app, Kirikiroid134::class.java), intent.component)
            val extras = requireNotNull(intent.extras)
            val entry = File(gameDir, "data.xp3").absolutePath
            assertEquals(entry, extras.getString(LaunchContract.PATH))
            assertEquals(entry, extras.getString(LaunchContract.GAME_PATH))
            assertEquals(path, extras.getString(LaunchContract.PROJECT_ROOT))
            assertEquals(path, extras.getString(LaunchContract.GAME_DIR))
            assertEquals(path, extras.getString(LaunchContract.ORIGINAL_PROJECT_ROOT))
            assertEquals(saveDir.absolutePath, extras.getString(LaunchContract.GAME_SAVE_ROOT))
            assertEquals(game.uri, extras.getString(LaunchContract.ROOT_URI))
            assertEquals(game.launchTarget, extras.getString(LaunchContract.LAUNCH_TARGET))
            assertEquals(LaunchContract.LAUNCH_MODE_KIRIKIROID2, extras.getString(LaunchContract.LAUNCH_MODE))
            assertBooleanExtra(extras, KrkrStartupDialogPolicy.EXTRA_ENABLED, true)
            assertBooleanExtra(extras, LaunchContract.SAF_FILE_FALLBACK, false)
            assertBooleanExtra(extras, LaunchContract.SCOPED_SAVE_DIR, false)
            assertFalse(extras.containsKey(LaunchContract.SCOPED_SAVE_ROOT))
            assertEquals("true", extras.getString(LaunchContract.FOCUS))
            assertEquals("1.3.4", extras.getString(LaunchContract.KR_ENGINE_VERSION))

            assertEquals("/fixture/font.ttf", extras.getString(LaunchContract.DEFAULT_FONT))
            assertEquals("/global/font.ttf", extras.getString(LaunchContract.FONT_GLOBAL_DEFAULT))
            assertEquals(LaunchContract.SCOPE_GAME, extras.getString(LaunchContract.FONT_SCOPE_DEFAULT))
            assertBooleanExtra(extras, LaunchContract.FORCE_DEFAULT_FONT, true)
            assertBooleanExtra(extras, LaunchContract.FONT_GLOBAL_FORCE, true)
            assertEquals(LaunchContract.SCOPE_GAME, extras.getString(LaunchContract.FONT_SCOPE_FORCE))

            assertTrue(extras.get(LaunchContract.GRAPHICS_FILTER_CHAIN) is String)
            assertBooleanExtra(extras, LaunchContract.GRAPHICS_FILTER_ENABLED, true)
            assertBooleanExtra(extras, LaunchContract.GRAPHICS_FILTER_ANALYZER, true)
            assertEquals("bottom", extras.getString(LaunchContract.GRAPHICS_FILTER_ANALYZER_POSITION))
            assertTrue(extras.get(LaunchContract.GRAPHICS_FILTER_REFRESH_INTERVAL_MS) is Int)

            val patchTarget = File(gameDir, "patch.tjs")
            val patchOverlay = File(requireNotNull(extras.getString(LaunchContract.KR_PATCH_OVERLAY_PATH)))
            assertTrue(patchOverlay.isFile)
            assertEquals(patchTarget.absolutePath, extras.getString(LaunchContract.KR_PATCH_OVERLAY_TARGET))
            assertEquals(EngineSettingsStore.KR_PATCH_OVERLAY_AUTO, extras.getString(LaunchContract.KR_PATCH_OVERLAY_MODE))
            val patchOverlayRoot = File(context.filesDir, "krkr_patch_overlay").absolutePath
            assertTrue(patchOverlay.absolutePath.startsWith(patchOverlayRoot))
            val overlayText = patchOverlay.readText()
            assertTrue(overlayText.contains("System.setArgument(\"-fixture\",\"keep\");"))
            assertTrue(overlayText.contains("TYRANOR_NEXT_FBF_STEAM_STUB_V1"))
            assertFalse(overlayText.contains("TYRANOR_NEXT_KRKR_PATCH_OVERLAY_V1"))
            // The source patch stays untouched; the engine redirects reads to the private overlay.
            assertEquals("System.setArgument(\"-fixture\",\"keep\");\n", patchTarget.readText())

            val configTarget = File(gameDir, "ds.ini")
            val configOverlay = File(requireNotNull(extras.getString(LaunchContract.KR_STEAM_CONFIG_OVERLAY_PATH)))
            assertTrue(configOverlay.isFile)
            assertEquals(configTarget.absolutePath, extras.getString(LaunchContract.KR_STEAM_CONFIG_OVERLAY_TARGET))
            val configOverlayRoot = File(context.filesDir, "krkr_config_overlay").absolutePath
            assertTrue(configOverlay.absolutePath.startsWith(configOverlayRoot))
            assertEquals("Language=schinese\nKeep=1\n", configOverlay.readText())
            assertEquals("Language=english\nKeep=1\n", configTarget.readText())

            val prefsJson = extras.getString(LaunchContract.KR_ENGINE_PREFS)
            assertFalse(prefsJson.isNullOrBlank())
            val prefs = JSONObject(requireNotNull(prefsJson))
            assertEquals(
                LaunchContract.SCOPE_GLOBAL,
                prefs.getJSONObject(EngineSettingsStore.ENGINE_RENDERER).getString("s"),
            )
            assertFalse(extras.containsKey(LaunchContract.BASE_DOC))
            assertFalse(extras.containsKey(LaunchContract.SAF_MIRROR_ROOT))
            assertFalse(extras.containsKey(LaunchContract.SAF_MIRROR_INDEX))
            assertFalse(extras.containsKey(LaunchContract.SAF_MIRROR_FILES))
        }
    }

    @Test
    fun kirikiroid139DispatchKeepsFontsUnconditionalAndUsesScopedSaveAndForcedPatch() = runBlocking {
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.KIRIKIRI)
        val fixtureRoot = dir("kr139")
        val context = isolated(fixtureRoot)
        val gameDir = File(fixtureRoot, "game").apply { mkdirs() }
        File(gameDir, "data.xp3").writeBytes(byteArrayOf())
        val path = gameDir.absolutePath
        val game = game("content://builtin-fixture/kr139/${UUID.randomUUID()}")
        val settings = settingsFor(game, path).copy(
            krKernel = EngineSettingsStore.KERNEL_KIRIKIRI2,
            krEngineVersion = EngineSettingsStore.KR_139,
            krScopedSaveDir = true,
            krSkipStartupDialogs = false,
            krDefaultFont = "",
            krForceDefaultFont = false,
            krDefaultFontGameScope = false,
            krForceFontGameScope = false,
            krGlobalDefaultFont = "",
            krGlobalForceFont = false,
            krPatchOverlayMode = EngineSettingsStore.KR_PATCH_OVERLAY_FORCE,
            krGraphics = GraphicsSettings.defaults(GraphicsFamily.KR),
        )

        val prepared = adapter.prepareLaunch(context, game, path, settings)
        assertNull(prepared.failure)
        val expectedSave = KrSaveDirectories.scoped(context.filesDir, game.uri)
        assertTrue("scoped Kirikiroid2 save dir must be created", expectedSave.isDirectory)

        val dispatched = adapter.buildDispatchIntent(context, game, path, settings, null, prepared)
        assertNull(dispatched.failure)
        val intent = requireNotNull(dispatched.intent)
        assertEquals(ComponentName(app, Kirikiroid139::class.java), intent.component)
        val extras = requireNotNull(intent.extras)
        val entry = File(gameDir, "data.xp3").absolutePath
        assertEquals(entry, extras.getString(LaunchContract.PATH))
        assertEquals(entry, extras.getString(LaunchContract.GAME_PATH))
        assertEquals(path, extras.getString(LaunchContract.PROJECT_ROOT))
        assertEquals(path, extras.getString(LaunchContract.GAME_DIR))
        assertEquals(path, extras.getString(LaunchContract.ORIGINAL_PROJECT_ROOT))
        assertEquals(expectedSave.absolutePath, extras.getString(LaunchContract.GAME_SAVE_ROOT))
        assertEquals(game.uri, extras.getString(LaunchContract.ROOT_URI))
        assertEquals(game.launchTarget, extras.getString(LaunchContract.LAUNCH_TARGET))
        assertEquals(LaunchContract.LAUNCH_MODE_KIRIKIROID2, extras.getString(LaunchContract.LAUNCH_MODE))
        assertBooleanExtra(extras, KrkrStartupDialogPolicy.EXTRA_ENABLED, false)
        assertBooleanExtra(extras, LaunchContract.SAF_FILE_FALLBACK, false)
        assertBooleanExtra(extras, LaunchContract.SCOPED_SAVE_DIR, true)
        assertEquals(expectedSave.absolutePath, extras.getString(LaunchContract.SCOPED_SAVE_ROOT))
        assertEquals("true", extras.getString(LaunchContract.FOCUS))
        assertEquals("1.3.9", extras.getString(LaunchContract.KR_ENGINE_VERSION))

        // Empty/disabled font values and global references are still always sent.
        assertEquals("", extras.getString(LaunchContract.DEFAULT_FONT))
        assertEquals("", extras.getString(LaunchContract.FONT_GLOBAL_DEFAULT))
        assertBooleanExtra(extras, LaunchContract.FORCE_DEFAULT_FONT, false)
        assertBooleanExtra(extras, LaunchContract.FONT_GLOBAL_FORCE, false)
        assertFalse(extras.containsKey(LaunchContract.FONT_SCOPE_DEFAULT))
        assertFalse(extras.containsKey(LaunchContract.FONT_SCOPE_FORCE))

        assertTrue(extras.get(LaunchContract.GRAPHICS_FILTER_CHAIN) is String)
        assertBooleanExtra(extras, LaunchContract.GRAPHICS_FILTER_ENABLED, false)
        assertBooleanExtra(extras, LaunchContract.GRAPHICS_FILTER_ANALYZER, false)
        assertTrue(extras.get(LaunchContract.GRAPHICS_FILTER_ANALYZER_POSITION) is String)
        assertTrue(extras.get(LaunchContract.GRAPHICS_FILTER_REFRESH_INTERVAL_MS) is Int)

        val patchTarget = File(gameDir, "patch.tjs")
        val patchOverlay = File(requireNotNull(extras.getString(LaunchContract.KR_PATCH_OVERLAY_PATH)))
        assertTrue(patchOverlay.isFile)
        assertEquals(patchTarget.absolutePath, extras.getString(LaunchContract.KR_PATCH_OVERLAY_TARGET))
        assertEquals(EngineSettingsStore.KR_PATCH_OVERLAY_FORCE, extras.getString(LaunchContract.KR_PATCH_OVERLAY_MODE))
        val overlayText = patchOverlay.readText()
        assertTrue(overlayText.contains("TYRANOR_NEXT_KRKR_PATCH_OVERLAY_V1"))
        assertFalse(overlayText.contains("TYRANOR_NEXT_FBF_STEAM_STUB_V1"))
        assertFalse("overlay must not write into the game directory", patchTarget.exists())
        assertFalse(extras.containsKey(LaunchContract.KR_STEAM_CONFIG_OVERLAY_TARGET))
        assertFalse(extras.containsKey(LaunchContract.KR_STEAM_CONFIG_OVERLAY_PATH))

        val prefsJson = extras.getString(LaunchContract.KR_ENGINE_PREFS)
        assertFalse(prefsJson.isNullOrBlank())
        assertTrue(JSONObject(requireNotNull(prefsJson)).length() > 0)
    }

    @Test
    fun kirikiroidMirrorPreparedResultFlowsIntoIntentExtrasAndScopedSaveRoot() = runBlocking {
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.KIRIKIRI)
        val fixtureRoot = dir("mirror")
        val context = isolated(fixtureRoot)
        val mirrorRoot = File(fixtureRoot, "mirror-root").apply { mkdirs() }
        File(mirrorRoot, "data.xp3").writeBytes(byteArrayOf())
        val mirrorSave = File(mirrorRoot, "savedata").apply { mkdirs() }
        val indexFile = File(fixtureRoot, "mirror.idx").apply { writeText("v2") }
        val preparedMirror = KrSafMirror.Prepared(mirrorRoot, indexFile, 42)
        // Logical removable path only: no directory is created under /storage by this test.
        val path = "/storage/9C33-6BBD/kr-mirror-${UUID.randomUUID()}"
        val game = game("content://fixture.invalid/tree/${UUID.randomUUID()}")
        val settings = settingsFor(game, path).copy(
            krKernel = EngineSettingsStore.KERNEL_KIRIKIRI2,
            krEngineVersion = EngineSettingsStore.KR_139,
            krScopedSaveDir = false,
            krPatchOverlayMode = EngineSettingsStore.KR_PATCH_OVERLAY_OFF,
        )

        val dispatched = adapter.buildDispatchIntent(
            context,
            game,
            path,
            settings,
            null,
            BuiltinPrepareResult(krSafMirror = preparedMirror),
        )
        assertNull(dispatched.failure)
        val intent = requireNotNull(dispatched.intent)
        assertEquals(ComponentName(app, Kirikiroid139::class.java), intent.component)
        val extras = requireNotNull(intent.extras)
        val entry = File(mirrorRoot, "data.xp3").absolutePath
        assertEquals(entry, extras.getString(LaunchContract.PATH))
        assertEquals(entry, extras.getString(LaunchContract.GAME_PATH))
        assertEquals(mirrorRoot.absolutePath, extras.getString(LaunchContract.PROJECT_ROOT))
        assertEquals(mirrorRoot.absolutePath, extras.getString(LaunchContract.GAME_DIR))
        assertEquals(path, extras.getString(LaunchContract.ORIGINAL_PROJECT_ROOT))
        assertEquals(mirrorSave.absolutePath, extras.getString(LaunchContract.GAME_SAVE_ROOT))
        assertEquals(game.uri, extras.getString(LaunchContract.ROOT_URI))
        assertEquals(game.launchTarget, extras.getString(LaunchContract.LAUNCH_TARGET))
        assertEquals(LaunchContract.LAUNCH_MODE_KIRIKIROID2, extras.getString(LaunchContract.LAUNCH_MODE))
        assertBooleanExtra(extras, LaunchContract.SAF_FILE_FALLBACK, true)
        assertEquals(game.uri, extras.getString(LaunchContract.BASE_DOC))
        assertEquals(mirrorRoot.absolutePath, extras.getString(LaunchContract.SAF_MIRROR_ROOT))
        assertEquals(indexFile.absolutePath, extras.getString(LaunchContract.SAF_MIRROR_INDEX))
        assertTrue(extras.get(LaunchContract.SAF_MIRROR_FILES) is Int)
        assertEquals(42, extras.getInt(LaunchContract.SAF_MIRROR_FILES, -1))
        assertBooleanExtra(extras, LaunchContract.SCOPED_SAVE_DIR, true)
        assertEquals(mirrorSave.absolutePath, extras.getString(LaunchContract.SCOPED_SAVE_ROOT))
        assertEquals("1.3.9", extras.getString(LaunchContract.KR_ENGINE_VERSION))
        assertEquals("", extras.getString(LaunchContract.DEFAULT_FONT))
        assertBooleanExtra(extras, LaunchContract.FORCE_DEFAULT_FONT, false)
        assertFalse(extras.containsKey(LaunchContract.KR_PATCH_OVERLAY_PATH))
        assertFalse(extras.containsKey(LaunchContract.KR_STEAM_CONFIG_OVERLAY_PATH))
        assertFalse("OFF overlay mode must not write into the mirror", File(mirrorRoot, "patch.tjs").exists())
        val native = adapter.buildDispatchIntent(
            context, game, path, settings.copy(krKernel = EngineSettingsStore.KERNEL_KRKRWGPU3),
            null, BuiltinPrepareResult(krSafMirror = preparedMirror),
        )
        val nativeIntent = requireNotNull(native.intent)
        assertEquals(ComponentName(app, KrkrWgpu3Activity::class.java), nativeIntent.component)
        val nativeExtras = requireNotNull(nativeIntent.extras)
        assertEquals(entry, nativeExtras.getStringArrayList(LaunchContract.GAME_ARGS)?.first())
        assertEquals("-savedir=${mirrorSave.absolutePath}", nativeExtras.getStringArrayList(LaunchContract.GAME_ARGS)?.last())
        for (key in listOf(LaunchContract.PROJECT_ROOT, LaunchContract.SAF_MIRROR_ROOT,
            LaunchContract.SAF_MIRROR_INDEX, LaunchContract.SCOPED_SAVE_ROOT)) {
            assertEquals(key, extras.getString(key), nativeExtras.getString(key))
        }
        assertBooleanExtra(nativeExtras, LaunchContract.SAF_FILE_FALLBACK, true)
        assertBooleanExtra(nativeExtras, LaunchContract.SCOPED_SAVE_DIR, true)
        assertFalse("mirror dispatch must not create the logical removable directory", File(path).exists())
    }

    @Test
    fun scopedDirectorySupportsAtomicPublicationOnAndroid() {
        val context = isolated(dir("publish"))
        val uri = "content://fixture.invalid/tree/${UUID.randomUUID()}"
        val destination = KrSaveDirectories.scoped(context.filesDir, uri)
        val source = File(context.filesDir, "krkr_mirror/game/savedata").apply { mkdirs() }
        File(source, "slot").writeText("progress")
        com.tyranor.next.core.game.save.SavePathSafety.requireSafeRoot(destination, context.filesDir)
        val external = requireNotNull(context.getExternalFilesDir(null))
        KrSaveDirectories.initialize(
            destination, listOf(File(external, "save/game"), source), uri, listOf(context.filesDir, external),
        )
        assertEquals("progress", File(destination, "slot").readText())
    }

    @Test
    fun migratesExternalSaveWithoutChangingOriginal() {
        val external = requireNotNull(app.getExternalFilesDir(null))
        val source = File(external, "save/kr-fixture-${UUID.randomUUID()}")
        val uri = "content://fixture.invalid/tree/${source.name}"
        val destination = KrSaveDirectories.scoped(isolated(dir("external")).filesDir, uri)
        check(source.mkdirs())
        try {
            File(source, "slot").writeText("external")
            KrSaveDirectories.initialize(destination, listOf(source), uri, listOf(external))
            assertEquals("external", File(destination, "slot").readText())
            assertEquals("external", File(source, "slot").readText())
        } finally {
            source.deleteRecursively()
        }
    }

    @Test
    fun bothKernelsUseTheSameMigratedSaveThroughManagementAndLaunch() = runBlocking {
        val context = isolated(dir("legacy"))
        val folder = File(context.cacheDir, "kr-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val path = folder.absolutePath
            val game = game(path)
            val legacy = File(context.filesDir, "krkr_mirror/${folder.name}/savedata").apply { mkdirs() }
            File(legacy, "slot.ksd").writeText("old")
            val manager = com.tyranor.next.core.game.save.GameSaveManager(context)
            val expected = requireNotNull(manager.directoryForIdentity(game))
            assertFalse(expected.exists())
            assertEquals(expected, manager.resolveSaveLocation(game).directory)
            assertEquals("old", File(expected, "slot.ksd").readText())
            File(expected, "slot.ksd").writeText("new")
            val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.KIRIKIRI)
            for (kernel in listOf(EngineSettingsStore.KERNEL_KIRIKIRI2, EngineSettingsStore.KERNEL_KRKRWGPU3)) {
                val settings = settingsFor(game, path).copy(krKernel = kernel, krScopedSaveDir = true)
                assertNull(adapter.prepareLaunch(context, game, path, settings).failure)
                val intent = adapter.buildIntent(context, path, game, settings)
                if (kernel == EngineSettingsStore.KERNEL_KIRIKIRI2) {
                    assertEquals(expected.absolutePath, intent.getStringExtra(LaunchContract.SCOPED_SAVE_ROOT))
                } else {
                    assertEquals("-savedir=${expected.absolutePath}", intent.getStringArrayListExtra(LaunchContract.GAME_ARGS)?.last())
                }
            }
            assertEquals("old", File(legacy, "slot.ksd").readText())
            assertEquals("new", File(expected, "slot.ksd").readText())
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun prepareLaunchReturnsTypedSaveDirectoryFailuresForUnscopedAndScopedPaths() = runBlocking {
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.KIRIKIRI)

        val unscopedRoot = dir("save-file")
        val unscopedContext = isolated(unscopedRoot)
        val unscopedGameDir = File(unscopedRoot, "game").apply { mkdirs() }
        val savedataFile = File(unscopedGameDir, "savedata").apply { writeText("blocker") }
        val unscopedPath = unscopedGameDir.absolutePath
        val unscopedGame = game("content://builtin-fixture/save/${UUID.randomUUID()}")
        val unscopedSettings = settingsFor(unscopedGame, unscopedPath).copy(
            krKernel = EngineSettingsStore.KERNEL_KIRIKIRI2,
            krScopedSaveDir = false,
            krPatchOverlayMode = EngineSettingsStore.KR_PATCH_OVERLAY_OFF,
        )
        val unscopedResult = adapter.prepareLaunch(unscopedContext, unscopedGame, unscopedPath, unscopedSettings)
        assertEquals(LaunchResult.Failure.KrkrSavePathNotDirectory(savedataFile.absolutePath), unscopedResult.failure)

        val scopedRoot = dir("save-scoped")
        val scopedContext = isolated(scopedRoot)
        val scopedGameDir = File(scopedRoot, "game").apply { mkdirs() }
        val scopedPath = scopedGameDir.absolutePath
        val scopedGame = game("content://builtin-fixture/save/${UUID.randomUUID()}")
        val scopedExpected = KrSaveDirectories.scoped(scopedContext.filesDir, scopedGame.uri)
        scopedExpected.parentFile!!.apply { parentFile!!.mkdirs() }.writeText("blocker")
        val scopedSettings = settingsFor(scopedGame, scopedPath).copy(
            krKernel = EngineSettingsStore.KERNEL_KIRIKIRI2,
            krScopedSaveDir = true,
            krPatchOverlayMode = EngineSettingsStore.KR_PATCH_OVERLAY_OFF,
        )
        val scopedResult = adapter.prepareLaunch(scopedContext, scopedGame, scopedPath, scopedSettings)
        assertEquals(
            LaunchResult.Failure.KrkrSaveDirUnavailable(scopedExpected.absolutePath, scoped = true),
            scopedResult.failure,
        )
    }

    @Test
    fun prepareLaunchMapsMirrorPreparationStagesWithoutTouchingRemovableStorage() = runBlocking {
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.KIRIKIRI)

        val sourceRoot = dir("mirror-source")
        val sourceContext = isolated(sourceRoot)
        val sourcePath = "/storage/9C33-6BBD/kr-fixture-${UUID.randomUUID()}"
        val sourceGame = game("content://fixture.invalid/no-tree/${UUID.randomUUID()}")
        val sourceSettings = settingsFor(sourceGame, sourcePath).copy(
            krKernel = EngineSettingsStore.KERNEL_KIRIKIRI2,
            krScopedSaveDir = false,
            krPatchOverlayMode = EngineSettingsStore.KR_PATCH_OVERLAY_OFF,
        )
        val sourceResult = adapter.prepareLaunch(sourceContext, sourceGame, sourcePath, sourceSettings)
        assertEquals(
            LaunchResult.Failure.KrkrMirrorPrepareFailed(MirrorPrepareStage.SOURCE_UNRESOLVED, sourcePath),
            sourceResult.failure,
        )

        val indexRoot = dir("mirror-index")
        val indexContext = isolated(indexRoot, blockIndexDir = true)
        val indexPath = "/storage/9C33-6BBD/kr-fixture-${UUID.randomUUID()}"
        val indexGame = game("content://fixture.invalid/no-tree/${UUID.randomUUID()}")
        val indexSettings = settingsFor(indexGame, indexPath).copy(
            krKernel = EngineSettingsStore.KERNEL_KIRIKIRI2,
            krScopedSaveDir = false,
            krPatchOverlayMode = EngineSettingsStore.KR_PATCH_OVERLAY_OFF,
        )
        val indexResult = adapter.prepareLaunch(indexContext, indexGame, indexPath, indexSettings)
        assertEquals(
            LaunchResult.Failure.KrkrMirrorPrepareFailed(MirrorPrepareStage.CREATE_FAILED, "krkr_saf_index"),
            indexResult.failure,
        )
        assertFalse("prepare failure must stop before touching the removable path", File(sourcePath).exists())
        assertFalse("prepare failure must stop before touching the removable path", File(indexPath).exists())
    }

    private fun assertHost(plan: BuiltinLaunchPlan, suffix: String) {
        val component = ComponentName(app, plan.activity)
        val info = requireNotNull(Intent(app, plan.activity).resolveActivityInfo(app.packageManager, 0))
        assertEquals(component.className, info.name)
        assertEquals(app.packageName + suffix, info.processName)
        assertFalse(info.exported)
        assertEquals(
            BuiltinEngineRegistry.Identity(BuiltinEngineRegistry.Role.GAME, EngineType.KIRIKIRI),
            BuiltinEngineRegistry.identify(plan.activity, plan.discriminator),
        )
    }

    private fun assertKrkrWgpu3Intent(
        intent: Intent,
        context: Context,
        game: ScanGame,
        path: String,
        entry: String,
        saveDir: File,
        skipStartupDialogs: Boolean,
    ) {
        assertEquals(ComponentName(app, KrkrWgpu3Activity::class.java), intent.component)
        val extras = requireNotNull(intent.extras)
        assertEquals(
            setOf(
                LaunchContract.GRAPHICS_FILTER_CHAIN,
                LaunchContract.GRAPHICS_FILTER_ENABLED,
                LaunchContract.GRAPHICS_FILTER_ANALYZER,
                LaunchContract.GRAPHICS_FILTER_ANALYZER_POSITION,
                LaunchContract.GRAPHICS_FILTER_REFRESH_INTERVAL_MS,
                LaunchContract.GAME_ARGS,
                LaunchContract.PATH,
                LaunchContract.GAME_PATH,
                LaunchContract.PROJECT_ROOT,
                LaunchContract.GAME_DIR,
                LaunchContract.ROOT_URI,
                LaunchContract.LAUNCH_TARGET,
                LaunchContract.LAUNCH_MODE,
                KrkrStartupDialogPolicy.EXTRA_ENABLED,
                LaunchContract.FOCUS,
            ),
            extras.keySet(),
        )
        assertEquals(
            listOf(entry, "-render=software", "-savedir=${saveDir.absolutePath}"),
            extras.getStringArrayList(LaunchContract.GAME_ARGS),
        )
        assertEquals(path, extras.getString(LaunchContract.PATH))
        assertEquals(entry, extras.getString(LaunchContract.GAME_PATH))
        assertEquals(path, extras.getString(LaunchContract.PROJECT_ROOT))
        assertEquals(path, extras.getString(LaunchContract.GAME_DIR))
        assertEquals(game.uri, extras.getString(LaunchContract.ROOT_URI))
        assertEquals(game.launchTarget, extras.getString(LaunchContract.LAUNCH_TARGET))
        assertEquals(LaunchContract.LAUNCH_MODE_KRKRWGPU3, extras.getString(LaunchContract.LAUNCH_MODE))
        assertBooleanExtra(extras, KrkrStartupDialogPolicy.EXTRA_ENABLED, skipStartupDialogs)
        assertEquals("true", extras.getString(LaunchContract.FOCUS))
        // krkrwgpu3 has no graphics family support: requested filters are explicitly disabled.
        assertTrue(extras.get(LaunchContract.GRAPHICS_FILTER_CHAIN) is String)
        assertBooleanExtra(extras, LaunchContract.GRAPHICS_FILTER_ENABLED, false)
        assertBooleanExtra(extras, LaunchContract.GRAPHICS_FILTER_ANALYZER, false)
        assertEquals("bottom", extras.getString(LaunchContract.GRAPHICS_FILTER_ANALYZER_POSITION))
        assertTrue(extras.get(LaunchContract.GRAPHICS_FILTER_REFRESH_INTERVAL_MS) is Int)
        for (key in listOf(
            LaunchContract.ORIGINAL_PROJECT_ROOT,
            LaunchContract.GAME_SAVE_ROOT,
            LaunchContract.SCOPED_SAVE_DIR,
            LaunchContract.SCOPED_SAVE_ROOT,
            LaunchContract.SAF_FILE_FALLBACK,
            LaunchContract.BASE_DOC,
            LaunchContract.SAF_MIRROR_ROOT,
            LaunchContract.SAF_MIRROR_INDEX,
            LaunchContract.SAF_MIRROR_FILES,
            LaunchContract.DEFAULT_FONT,
            LaunchContract.FORCE_DEFAULT_FONT,
            LaunchContract.FONT_GLOBAL_DEFAULT,
            LaunchContract.FONT_GLOBAL_FORCE,
            LaunchContract.KR_ENGINE_VERSION,
            LaunchContract.KR_ENGINE_PREFS,
            LaunchContract.KR_PATCH_OVERLAY_TARGET,
            LaunchContract.KR_PATCH_OVERLAY_PATH,
            LaunchContract.KR_PATCH_OVERLAY_MODE,
            LaunchContract.KR_STEAM_CONFIG_OVERLAY_TARGET,
            LaunchContract.KR_STEAM_CONFIG_OVERLAY_PATH,
        )) {
            assertFalse("unexpected krkrwgpu3 extra $key", extras.containsKey(key))
        }
        assertTrue(context.filesDir.isDirectory)
    }

    private fun assertBooleanExtra(extras: Bundle, key: String, expected: Boolean) {
        val actual = extras.get(key)
        assertTrue("$key must be Boolean", actual is Boolean)
        assertEquals(key, expected, actual)
    }

    /** Isolated private directories so overlays, saves and mirrors never touch the real app data. */
    private fun isolated(fixtureRoot: File, blockIndexDir: Boolean = false): Context {
        val files = File(fixtureRoot, "files").apply { mkdirs() }
        val noBackup = File(fixtureRoot, "no_backup").apply { mkdirs() }
        val external = File(fixtureRoot, "external").apply { mkdirs() }
        if (blockIndexDir) File(noBackup, "krkr_saf_index").writeText("blocker")
        return object : ContextWrapper(app) {
            // KrSafMirror.prepare reads noBackupFilesDir through applicationContext.
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
            override fun getNoBackupFilesDir(): File = noBackup
            override fun getExternalFilesDir(type: String?): File? = external
            override fun getSystemService(name: String): Any? =
                if (name == Context.ACTIVITY_SERVICE) null else super.getSystemService(name)
        }
    }

    private fun settingsFor(game: ScanGame, path: String): ResolvedEngineSettings =
        EngineSettingsResolver.resolve(app, game, path).copy(
            krKernel = EngineSettingsStore.KERNEL_KIRIKIRI2,
            krEngineVersion = EngineSettingsStore.KR_139,
            krRenderer = EngineSettingsStore.RENDERER_OPENGL,
            krScopedSaveDir = false,
            krSkipStartupDialogs = false,
            krDefaultFont = "",
            krForceDefaultFont = false,
            krDefaultFontGameScope = false,
            krForceFontGameScope = false,
            krGlobalDefaultFont = "",
            krGlobalForceFont = false,
            krPatchOverlayMode = EngineSettingsStore.KR_PATCH_OVERLAY_OFF,
            krGraphics = GraphicsSettings.defaults(GraphicsFamily.KR),
        )

    private fun dir(name: String): File = File(root, "$name-${UUID.randomUUID()}").apply {
        check(mkdirs() || isDirectory) { "fixture directory was not created" }
    }

    private fun game(uri: String) = ScanGame(
        title = "Fixture",
        uri = uri,
        engine = EngineType.KIRIKIRI,
        launchTarget = "data.xp3",
    )
}
