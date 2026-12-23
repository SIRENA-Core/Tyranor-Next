package com.tyranor.next.core.engine.builtin

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.akira.tyranoemu.remote.ArtemisActivityClean
import com.akira.tyranoemu.remote.ArtemisActivityV1
import com.akira.tyranoemu.remote.ArtemisActivityV2
import com.akira.tyranoemu.remote.ArtemisActivityV6
import com.core.engine.LaunchContract
import com.ies_net.artemis.VideoViewActivity
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.launch.EngineLauncher
import com.tyranor.next.core.game.launch.LaunchResult
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.settings.EngineSettingsResolver
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.GraphicsFamily
import com.tyranor.next.core.settings.GraphicsSettings
import com.tyranor.next.core.settings.ResolvedEngineSettings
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

/** Exercises the real Artemis launch Intent and preparation without starting a host or native code. */
@RunWith(AndroidJUnit4::class)
class BuiltinArtemisContractDeviceTest {
    private val app: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(app.cacheDir, "builtin-artemis-${UUID.randomUUID()}")

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    @Test
    fun artemisPlansUseExpectedHostsOptionalIjkPackAndIdentity() {
        val defaultPlan = requireNotNull(BuiltinEngineRegistry.resolve(EngineType.ARTEMIS))
        assertEquals(ArtemisActivityV1::class.java, defaultPlan.activity)
        assertEquals("ijk", defaultPlan.pack)
        assertTrue(defaultPlan.optionalPack)
        assertNull(defaultPlan.discriminator)
        assertTrue(EngineType.ARTEMIS in BuiltinEngineRegistry.migrated)
        assertEquals(19, BuiltinEngineRegistry.migrated.size)

        val expected = mapOf(
            "1" to ArtemisActivityV1::class.java,
            "internal.artemis" to ArtemisActivityV1::class.java,
            "2" to ArtemisActivityV2::class.java,
            "internal.artemis.compat" to ArtemisActivityV2::class.java,
            "6" to ArtemisActivityV6::class.java,
            "internal.artemis.v6" to ArtemisActivityV6::class.java,
            "clean" to ArtemisActivityClean::class.java,
        )
        for ((version, activity) in expected) {
            val plan = requireNotNull(BuiltinEngineRegistry.resolve(EngineType.ARTEMIS, version)) { version }
            assertEquals(version, activity, plan.activity)
            assertEquals(version, "ijk", plan.pack)
            assertTrue(version, plan.optionalPack)
            assertNull(version, plan.discriminator)
            assertEquals(
                version,
                BuiltinEngineRegistry.Identity(BuiltinEngineRegistry.Role.GAME, EngineType.ARTEMIS),
                BuiltinEngineRegistry.identify(activity),
            )
        }
        assertEquals(
            ArtemisActivityV1::class.java,
            requireNotNull(BuiltinEngineRegistry.resolve(EngineType.ARTEMIS, "5")).activity,
        )
        assertEquals(
            BuiltinEngineRegistry.Identity(BuiltinEngineRegistry.Role.VIDEO, EngineType.ARTEMIS),
            BuiltinEngineRegistry.identify(VideoViewActivity::class.java),
        )

        val game = game(EngineType.ARTEMIS)
        assertEquals(
            listOf(BuiltinRuntimePack("ijk", optional = true)),
            BuiltinEngineRegistry.runtimePacks(EngineType.ARTEMIS, resolveSettings(game, root.path)),
        )
    }

    @Test
    fun artemisCleanKernelBuildsExactLegacyIntentWithoutGraphicsOrFallbackExtras() = runBlocking {
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.ARTEMIS)
        val missingDir = File(root, "artemis-clean-missing-${UUID.randomUUID()}")
        val path = missingDir.absolutePath
        val game = fileGame(missingDir)
        val settings = resolveSettings(game, path).copy(
            artKernel = EngineSettingsStore.ART_KERNEL_CLEAN,
            artVersion = "2",
            artAutoPatch = EngineSettingsStore.AUTO_PATCH_AUTO,
            artGraphics = GraphicsSettings.defaults(GraphicsFamily.ARTEMIS),
        )

        assertCleanIntent(adapter.buildIntent(app, path, game, settings), game, path)
        val dispatched = adapter.buildDispatchIntent(app, game, path, settings, EngineLauncher.ArtemisPatchChoice.ALWAYS)
        assertNull(dispatched.failure)
        assertCleanIntent(requireNotNull(dispatched.intent), game, path)
        assertFalse(missingDir.exists())
    }

    @Test
    fun artemisOfficialDispatchReturnsTypedSettingsUnavailableWhenAndroidSettingsCannotApply() = runBlocking {
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.ARTEMIS)
        val fixture = dir("artemis-settings-failure")
        val game = fileGame(fixture)
        val settings = deterministicSettings(game, fixture.absolutePath).copy(
            artVersion = "2",
            artResolution = "1280x720",
        )

        val result = adapter.buildDispatchIntent(app, game, fixture.absolutePath, settings, patchChoice = null)
        assertEquals(LaunchResult.Failure.ArtemisSettingsUnavailable, result.failure)
        assertNull(result.intent)
        assertTrue(fixture.listFiles().isNullOrEmpty())

        val missing = File(root, "artemis-missing-${UUID.randomUUID()}")
        val missingResult = adapter.buildDispatchIntent(
            app,
            fileGame(missing),
            missing.absolutePath,
            deterministicSettings(game, missing.absolutePath).copy(artVersion = "2"),
            patchChoice = null,
        )
        assertEquals(LaunchResult.Failure.ArtemisSettingsUnavailable, missingResult.failure)
        assertNull(missingResult.intent)
        assertFalse(missing.exists())
    }

    @Test
    fun artemisOfficialBuildsExpectedExtrasAndFallbackFieldsWithoutPreparingNativeHost() = runBlocking {
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.ARTEMIS)
        val fixture = dir("artemis-official")
        val game = fileGame(fixture)
        val path = fixture.absolutePath
        val settings = deterministicSettings(game, path)

        val manualV2 = settings.copy(artVersion = "2")
        val syncIntent = adapter.buildIntent(app, path, game, manualV2)
        assertOfficialIntent(
            intent = syncIntent,
            game = game,
            path = path,
            activity = ArtemisActivityV2::class.java,
            libraryName = "artemis-compatible",
            version = "2",
            stage = 1,
            fallbackVersions = "2",
            reason = "manual",
        )
        val dispatchedV2 = adapter.buildDispatchIntent(app, game, path, manualV2, patchChoice = null)
        assertNull(dispatchedV2.failure)
        assertOfficialIntent(
            intent = requireNotNull(dispatchedV2.intent),
            game = game,
            path = path,
            activity = ArtemisActivityV2::class.java,
            libraryName = "artemis-compatible",
            version = "2",
            stage = 1,
            fallbackVersions = "2",
            reason = "manual",
        )

        val legacyV6 = adapter.buildDispatchIntent(
            app,
            game,
            path,
            settings.copy(artVersion = "internal.artemis.v6"),
            patchChoice = null,
        )
        assertNull(legacyV6.failure)
        assertOfficialIntent(
            intent = requireNotNull(legacyV6.intent),
            game = game,
            path = path,
            activity = ArtemisActivityV6::class.java,
            libraryName = "artemis-v6",
            version = "6",
            stage = 2,
            fallbackVersions = "6",
            reason = "manual",
        )

        // patchChoice NEVER 强制 autoPatch=off，即使版本为 auto 也禁用自动回退。
        val autoDisabled = adapter.buildDispatchIntent(
            app,
            game,
            path,
            settings.copy(
                artVersion = EngineSettingsStore.ART_ENGINE_AUTO,
                artAutoPatch = EngineSettingsStore.AUTO_PATCH_AUTO,
            ),
            patchChoice = EngineLauncher.ArtemisPatchChoice.NEVER,
        )
        assertNull(autoDisabled.failure)
        assertOfficialIntent(
            intent = requireNotNull(autoDisabled.intent),
            game = game,
            path = path,
            activity = ArtemisActivityV1::class.java,
            libraryName = "artemis",
            version = "1",
            stage = 0,
            fallbackVersions = "1",
            reason = "manual",
        )
        assertTrue(fixture.listFiles().isNullOrEmpty())
    }

    private fun assertCleanIntent(intent: Intent, game: ScanGame, path: String) {
        assertEquals(ComponentName(app, ArtemisActivityClean::class.java), intent.component)
        val extras = requireNotNull(intent.extras)
        assertEquals(
            setOf(
                LaunchContract.PATH,
                LaunchContract.GAME_PATH,
                LaunchContract.ROOT_URI,
                LaunchContract.LAUNCH_TARGET,
                LaunchContract.LAUNCH_MODE,
                LaunchContract.SCOPED_SAVE_DIR,
                LaunchContract.ENGINE_LIB_NAME,
                LaunchContract.ARTEMIS_AUTO_FALLBACK,
                LaunchContract.ARTEMIS_CURRENT_VERSION,
            ),
            extras.keySet(),
        )
        assertEquals(path, extras.getString(LaunchContract.PATH))
        assertEquals(path, extras.getString(LaunchContract.GAME_PATH))
        assertEquals(game.uri, extras.getString(LaunchContract.ROOT_URI))
        assertEquals(game.launchTarget, extras.getString(LaunchContract.LAUNCH_TARGET))
        assertEquals(LaunchContract.LAUNCH_MODE_ARTEMIS, extras.getString(LaunchContract.LAUNCH_MODE))
        assertBooleanExtra(extras, LaunchContract.SCOPED_SAVE_DIR, false)
        assertEquals("artemis-clean", extras.getString(LaunchContract.ENGINE_LIB_NAME))
        assertBooleanExtra(extras, LaunchContract.ARTEMIS_AUTO_FALLBACK, false)
        assertEquals("clean", extras.getString(LaunchContract.ARTEMIS_CURRENT_VERSION))
        for (key in listOf(
            LaunchContract.GRAPHICS_FILTER_CHAIN,
            LaunchContract.GRAPHICS_FILTER_ENABLED,
            LaunchContract.GRAPHICS_FILTER_ANALYZER,
            LaunchContract.GRAPHICS_FILTER_ANALYZER_POSITION,
            LaunchContract.GRAPHICS_FILTER_REFRESH_INTERVAL_MS,
            LaunchContract.ARTEMIS_GRAPHICS_REQUESTED_ENABLED,
            LaunchContract.ARTEMIS_GRAPHICS_REQUESTED_ANALYZER,
            LaunchContract.ARTEMIS_FALLBACK_STAGE,
            LaunchContract.ARTEMIS_FALLBACK_VERSIONS,
            LaunchContract.ARTEMIS_FALLBACK_INDEX,
            LaunchContract.ARTEMIS_AUTO_PLAN_REASON,
        )) {
            assertFalse("unexpected extra $key", intent.hasExtra(key))
        }
    }

    private fun assertOfficialIntent(
        intent: Intent,
        game: ScanGame,
        path: String,
        activity: Class<*>,
        libraryName: String,
        version: String,
        stage: Int,
        fallbackVersions: String,
        reason: String,
    ) {
        assertEquals(ComponentName(app, activity), intent.component)
        val extras = requireNotNull(intent.extras)
        assertEquals(
            setOf(
                LaunchContract.PATH,
                LaunchContract.GAME_PATH,
                LaunchContract.ROOT_URI,
                LaunchContract.LAUNCH_TARGET,
                LaunchContract.LAUNCH_MODE,
                LaunchContract.SCOPED_SAVE_DIR,
                LaunchContract.ENGINE_LIB_NAME,
                LaunchContract.ARTEMIS_AUTO_FALLBACK,
                LaunchContract.ARTEMIS_FALLBACK_STAGE,
                LaunchContract.ARTEMIS_CURRENT_VERSION,
                LaunchContract.ARTEMIS_FALLBACK_VERSIONS,
                LaunchContract.ARTEMIS_FALLBACK_INDEX,
                LaunchContract.ARTEMIS_AUTO_PLAN_REASON,
                LaunchContract.GRAPHICS_FILTER_CHAIN,
                LaunchContract.GRAPHICS_FILTER_ENABLED,
                LaunchContract.GRAPHICS_FILTER_ANALYZER,
                LaunchContract.GRAPHICS_FILTER_ANALYZER_POSITION,
                LaunchContract.GRAPHICS_FILTER_REFRESH_INTERVAL_MS,
                LaunchContract.ARTEMIS_GRAPHICS_REQUESTED_ENABLED,
                LaunchContract.ARTEMIS_GRAPHICS_REQUESTED_ANALYZER,
            ),
            extras.keySet(),
        )
        assertEquals(path, extras.getString(LaunchContract.PATH))
        assertEquals(path, extras.getString(LaunchContract.GAME_PATH))
        assertEquals(game.uri, extras.getString(LaunchContract.ROOT_URI))
        assertEquals(game.launchTarget, extras.getString(LaunchContract.LAUNCH_TARGET))
        assertEquals(LaunchContract.LAUNCH_MODE_ARTEMIS, extras.getString(LaunchContract.LAUNCH_MODE))
        assertBooleanExtra(extras, LaunchContract.SCOPED_SAVE_DIR, false)
        assertEquals(libraryName, extras.getString(LaunchContract.ENGINE_LIB_NAME))
        assertBooleanExtra(extras, LaunchContract.ARTEMIS_AUTO_FALLBACK, false)
        assertTrue(extras.get(LaunchContract.ARTEMIS_FALLBACK_STAGE) is Int)
        assertEquals(stage, extras.getInt(LaunchContract.ARTEMIS_FALLBACK_STAGE, -1))
        assertEquals(version, extras.getString(LaunchContract.ARTEMIS_CURRENT_VERSION))
        assertEquals(fallbackVersions, extras.getString(LaunchContract.ARTEMIS_FALLBACK_VERSIONS))
        assertTrue(extras.get(LaunchContract.ARTEMIS_FALLBACK_INDEX) is Int)
        assertEquals(0, extras.getInt(LaunchContract.ARTEMIS_FALLBACK_INDEX, -1))
        assertEquals(reason, extras.getString(LaunchContract.ARTEMIS_AUTO_PLAN_REASON))
        assertTrue(extras.get(LaunchContract.GRAPHICS_FILTER_CHAIN) is String)
        assertBooleanExtra(extras, LaunchContract.GRAPHICS_FILTER_ENABLED, false)
        assertBooleanExtra(extras, LaunchContract.GRAPHICS_FILTER_ANALYZER, false)
        assertTrue(extras.get(LaunchContract.GRAPHICS_FILTER_ANALYZER_POSITION) is String)
        assertTrue(extras.get(LaunchContract.GRAPHICS_FILTER_REFRESH_INTERVAL_MS) is Int)
        assertBooleanExtra(extras, LaunchContract.ARTEMIS_GRAPHICS_REQUESTED_ENABLED, false)
        assertBooleanExtra(extras, LaunchContract.ARTEMIS_GRAPHICS_REQUESTED_ANALYZER, false)
    }

    private fun assertBooleanExtra(extras: Bundle, key: String, expected: Boolean) {
        val actual = extras.get(key)
        assertTrue("$key must be Boolean", actual is Boolean)
        assertEquals(key, expected, actual)
    }

    private fun deterministicSettings(game: ScanGame, path: String): ResolvedEngineSettings =
        resolveSettings(game, path).copy(
            artKernel = EngineSettingsStore.ART_KERNEL_OFFICIAL,
            artVersion = "2",
            artAutoPatch = EngineSettingsStore.AUTO_PATCH_OFF,
            artResolution = "",
            artSideCut = "",
            artSurfaceCacheSize = "",
            artFontCacheSize = "",
            artPowerSaving = "",
            artGraphics = GraphicsSettings.defaults(GraphicsFamily.ARTEMIS),
        )

    private fun dir(name: String): File = File(root, "$name-${UUID.randomUUID()}").apply {
        check(mkdirs() || isDirectory) { "fixture directory was not created" }
    }

    private fun fileGame(gameDir: File) = ScanGame(
        title = "Fixture",
        uri = Uri.fromFile(gameDir).toString(),
        engine = EngineType.ARTEMIS,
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
}
