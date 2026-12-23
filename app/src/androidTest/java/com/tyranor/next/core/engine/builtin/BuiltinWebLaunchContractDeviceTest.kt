package com.tyranor.next.core.engine.builtin

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.core.engine.EngineSessionRegistry
import com.core.engine.LaunchContract
import com.core.rpgmaker.RpgMakerActivity
import com.core.tyrano.TyranoActivity
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.launch.LaunchResult
import com.tyranor.next.core.game.model.GamePathUtils
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.settings.EngineSettingsResolver
import com.tyranor.next.core.settings.ResolvedEngineSettings
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises real Web / RPG Maker launch Intents without accessing live sessions or starting a host. */
@RunWith(AndroidJUnit4::class)
class BuiltinWebLaunchContractDeviceTest {
    private val app: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(app.cacheDir, "builtin-web-${UUID.randomUUID()}")

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    private data class WebCase(
        val engine: EngineType,
        val version: String?,
        val activity: Class<out Activity>,
        val type: String,
        val launchMode: String,
        val dedicated: Boolean,
    )

    private val cases = listOf(
        WebCase(EngineType.TYRANO, null, TyranoActivity::class.java, "Tyrano", "internal.tyrano", false),
        WebCase(EngineType.VN, null, TyranoActivity::class.java, "VN", "internal.vn", false),
        WebCase(EngineType.WEB_OTHER, null, TyranoActivity::class.java, "WebOther", "internal.webother", false),
        WebCase(EngineType.RPG_MV, "v0", TyranoActivity::class.java, "RPG", "internal.rpg", false),
        WebCase(EngineType.RPG_MV, "v1", RpgMakerActivity::class.java, "RPG", "internal.rpg", true),
        WebCase(EngineType.RPG_MV, "v2", RpgMakerActivity::class.java, "RPG", "internal.rpg", true),
        WebCase(EngineType.RPG_MZ, "v0", TyranoActivity::class.java, "RMMZ", "internal.rmmz", false),
        WebCase(EngineType.RPG_MZ, "v1", TyranoActivity::class.java, "RMMZ", "internal.rmmz", false),
        WebCase(EngineType.RPG_MZ, "v2", RpgMakerActivity::class.java, "RMMZ", "internal.rmmz", true),
    )

    @Test
    fun webAdaptersAreMigratedWithLiteralPlansAndNoRuntimePacks() {
        for (case in cases) {
            val label = "${case.engine} ${case.version}"
            assertTrue("$label migrated", BuiltinEngineRegistry.migrated.containsKey(case.engine))
            assertEquals("all built-in engines migrated", 19, BuiltinEngineRegistry.migrated.size)
            val adapter = BuiltinEngineRegistry.migrated.getValue(case.engine)
            assertTrue("$label adapter", adapter is WebHostAdapter)
            val plan = requireNotNull(BuiltinEngineRegistry.resolve(case.engine, case.version)) { label }
            assertEquals("$label activity", case.activity, plan.activity)
            assertEquals("$label discriminator", case.type, plan.discriminator)
            assertNull("$label pack", plan.pack)
            assertFalse("$label optionalPack", plan.optionalPack)
            assertTrue("$label no packs", adapter.plans.all { it.pack == null })
        }
    }

    @Test
    fun unavailableRpgVersionsFallBackToTyranoHostWithoutVersionExtras() {
        val fallbacks = listOf(
            Triple(EngineType.RPG_MV, "unavailable", "RPG"),
            Triple(EngineType.RPG_MV, "unknown", "RPG"),
            Triple(EngineType.RPG_MZ, "unavailable", "RMMZ"),
            Triple(EngineType.RPG_MZ, "v3", "RMMZ"),
        )
        for ((engine, version, type) in fallbacks) {
            val label = "$engine [$version]"
            val path = dir("web-fallback").absolutePath
            val game = game(engine)
            val settings = resolveSettings(game, path).copy(
                rpgMvVersion = if (engine == EngineType.RPG_MV) version else "v2",
                rpgMzVersion = if (engine == EngineType.RPG_MZ) version else "v2",
                webScopedSaveDir = false,
                rpgLegacyRenderer = true,
                rpgSteamCompat = true,
                rpgEffekseerMode = "on",
                rpgAudioStreaming = false,
            )
            val intent = BuiltinEngineRegistry.migrated.getValue(engine).buildIntent(app, path, game, settings)
            assertEquals("$label component", ComponentName(app, TyranoActivity::class.java), intent.component)
            assertEquals("$label type", type, intent.getStringExtra(LaunchContract.TYPE))
            assertFalse("$label webShellPort", intent.hasExtra(LaunchContract.WEB_SHELL_PORT))
            for (key in listOf(
                LaunchContract.RPG_MAKER_VERSION,
                LaunchContract.RPG_LEGACY_RENDERER,
                LaunchContract.RPG_STEAM_COMPAT,
                LaunchContract.RPG_EFFEKSEER_MODE,
                LaunchContract.RPG_AUDIO_STREAMING,
            )) {
                assertFalse("$label $key absent", intent.hasExtra(key))
            }
        }
    }

    @Test
    fun webIntentCarriesTargetPathAliasesTypeAndConditionalExtras() {
        for (case in cases) {
            val label = "${case.engine} ${case.version}"
            val path = dir("web-intent").absolutePath
            val game = game(case.engine)
            val settings = resolveSettings(game, path).copy(
                rpgMvVersion = if (case.engine == EngineType.RPG_MV) requireNotNull(case.version) else "v2",
                rpgMzVersion = if (case.engine == EngineType.RPG_MZ) requireNotNull(case.version) else "v2",
                webShellPort = 24444,
                webScopedSaveDir = false,
                webExternalNetwork = true,
                rpgMakerModEnabled = true,
                rpgLegacyRenderer = true,
                rpgSteamCompat = true,
                rpgEffekseerMode = "on",
                rpgAudioStreaming = false,
            )
            val intent = BuiltinEngineRegistry.migrated.getValue(case.engine).buildIntent(app, path, game, settings)
            assertEquals("$label component", ComponentName(app, case.activity), intent.component)
            for (key in listOf(
                LaunchContract.PATH,
                LaunchContract.GAME_PATH,
                LaunchContract.PROJECT_ROOT,
                LaunchContract.GAME_DIR,
            )) {
                assertEquals("$label $key", path, intent.getStringExtra(key))
            }
            assertEquals("$label rootUri", game.uri, intent.getStringExtra(LaunchContract.ROOT_URI))
            assertEquals("$label target", game.launchTarget, intent.getStringExtra(LaunchContract.LAUNCH_TARGET))
            assertEquals("$label type", case.type, intent.getStringExtra(LaunchContract.TYPE))
            assertEquals("$label launchMode", case.launchMode, intent.getStringExtra(LaunchContract.LAUNCH_MODE))
            if (case.engine == EngineType.TYRANO || case.engine == EngineType.VN || case.engine == EngineType.WEB_OTHER) {
                assertTrue("$label port present", intent.hasExtra(LaunchContract.WEB_SHELL_PORT))
                assertEquals("$label port", 24444, intent.getIntExtra(LaunchContract.WEB_SHELL_PORT, Int.MIN_VALUE))
            } else {
                assertFalse("$label port absent", intent.hasExtra(LaunchContract.WEB_SHELL_PORT))
            }
            assertBooleanExtra(intent, LaunchContract.SCOPED_SAVE_DIR, false, label)
            assertFalse("$label scopedRoot absent", intent.hasExtra(LaunchContract.SCOPED_SAVE_ROOT))
            assertBooleanExtra(intent, LaunchContract.WEB_EXTERNAL_NETWORK, true, label)
            assertBooleanExtra(intent, LaunchContract.RPG_MAKER_MOD_ENABLED, true, label)
            assertEquals("$label modGameId", game.uri, intent.getStringExtra(LaunchContract.RPG_MAKER_MOD_GAME_ID))
            if (case.dedicated) {
                assertTrue("$label rpgVersion present", intent.hasExtra(LaunchContract.RPG_MAKER_VERSION))
                assertEquals("$label rpgVersion", case.version, intent.getStringExtra(LaunchContract.RPG_MAKER_VERSION))
                assertBooleanExtra(intent, LaunchContract.RPG_LEGACY_RENDERER, true, label)
                assertBooleanExtra(intent, LaunchContract.RPG_STEAM_COMPAT, true, label)
                if (case.engine == EngineType.RPG_MZ) {
                    assertTrue("$label effekseer present", intent.hasExtra(LaunchContract.RPG_EFFEKSEER_MODE))
                    assertEquals("$label effekseer", "on", intent.getStringExtra(LaunchContract.RPG_EFFEKSEER_MODE))
                    assertBooleanExtra(intent, LaunchContract.RPG_AUDIO_STREAMING, false, label)
                } else {
                    assertFalse("$label mv effekseer absent", intent.hasExtra(LaunchContract.RPG_EFFEKSEER_MODE))
                    assertFalse("$label mv audio absent", intent.hasExtra(LaunchContract.RPG_AUDIO_STREAMING))
                }
            } else {
                for (key in listOf(
                    LaunchContract.RPG_MAKER_VERSION,
                    LaunchContract.RPG_LEGACY_RENDERER,
                    LaunchContract.RPG_STEAM_COMPAT,
                    LaunchContract.RPG_EFFEKSEER_MODE,
                    LaunchContract.RPG_AUDIO_STREAMING,
                )) {
                    assertFalse("$label $key absent", intent.hasExtra(key))
                }
            }
        }
    }

    @Test
    fun webBooleanExtrasKeepExplicitFalseAndResolvedDefaults() {
        val path = dir("web-flags").absolutePath

        val tyrano = game(EngineType.TYRANO)
        val tyranoSettings = resolveSettings(tyrano, path).copy(
            webShellPort = 25555,
            webScopedSaveDir = false,
            webExternalNetwork = false,
            rpgMakerModEnabled = false,
            rpgMvVersion = "v2",
            rpgMzVersion = "v2",
        )
        val tyranoIntent = BuiltinEngineRegistry.migrated.getValue(EngineType.TYRANO)
            .buildIntent(app, path, tyrano, tyranoSettings)
        assertBooleanExtra(tyranoIntent, LaunchContract.SCOPED_SAVE_DIR, false)
        assertEquals(25555, tyranoIntent.getIntExtra(LaunchContract.WEB_SHELL_PORT, Int.MIN_VALUE))
        assertBooleanExtra(tyranoIntent, LaunchContract.WEB_EXTERNAL_NETWORK, false)
        assertBooleanExtra(tyranoIntent, LaunchContract.RPG_MAKER_MOD_ENABLED, false)
        assertFalse(tyranoIntent.hasExtra(LaunchContract.RPG_MAKER_VERSION))
        assertFalse(tyranoIntent.hasExtra(LaunchContract.SCOPED_SAVE_ROOT))

        for (engine in listOf(EngineType.RPG_MV, EngineType.RPG_MZ)) {
            val game = game(engine)
            val settings = resolveSettings(game, path).copy(
                rpgMvVersion = "v2",
                rpgMzVersion = "v2",
                webScopedSaveDir = false,
                webExternalNetwork = false,
                rpgMakerModEnabled = false,
                rpgLegacyRenderer = false,
                rpgSteamCompat = false,
                rpgEffekseerMode = "off",
                rpgAudioStreaming = false,
            )
            val intent = BuiltinEngineRegistry.migrated.getValue(engine).buildIntent(app, path, game, settings)
            assertBooleanExtra(intent, LaunchContract.SCOPED_SAVE_DIR, false)
            assertBooleanExtra(intent, LaunchContract.WEB_EXTERNAL_NETWORK, false)
            assertBooleanExtra(intent, LaunchContract.RPG_MAKER_MOD_ENABLED, false)
            assertBooleanExtra(intent, LaunchContract.RPG_LEGACY_RENDERER, false)
            assertBooleanExtra(intent, LaunchContract.RPG_STEAM_COMPAT, false)
            assertEquals("v2", intent.getStringExtra(LaunchContract.RPG_MAKER_VERSION))
            if (engine == EngineType.RPG_MZ) {
                assertTrue(intent.hasExtra(LaunchContract.RPG_EFFEKSEER_MODE))
                assertEquals("off", intent.getStringExtra(LaunchContract.RPG_EFFEKSEER_MODE))
                assertBooleanExtra(intent, LaunchContract.RPG_AUDIO_STREAMING, false)
            } else {
                assertFalse(intent.hasExtra(LaunchContract.RPG_EFFEKSEER_MODE))
                assertFalse(intent.hasExtra(LaunchContract.RPG_AUDIO_STREAMING))
            }
        }

        for (engine in listOf(
            EngineType.TYRANO,
            EngineType.VN,
            EngineType.WEB_OTHER,
            EngineType.RPG_MV,
            EngineType.RPG_MZ,
        )) {
            val game = game(engine)
            val base = resolveSettings(game, path)
            val settings = if (engine == EngineType.RPG_MV || engine == EngineType.RPG_MZ) {
                base.copy(rpgMvVersion = "v2", rpgMzVersion = "v2")
            } else {
                base
            }
            val intent = BuiltinEngineRegistry.migrated.getValue(engine).buildIntent(app, path, game, settings)
            assertBooleanExtra(intent, LaunchContract.SCOPED_SAVE_DIR, settings.webScopedSaveDir, "$engine defaults")
            assertBooleanExtra(intent, LaunchContract.WEB_EXTERNAL_NETWORK, settings.webExternalNetwork, "$engine defaults")
            assertBooleanExtra(intent, LaunchContract.RPG_MAKER_MOD_ENABLED, settings.rpgMakerModEnabled, "$engine defaults")
            assertTrue("$engine missing modGameId", intent.hasExtra(LaunchContract.RPG_MAKER_MOD_GAME_ID))
            assertEquals("$engine modGameId", game.uri, intent.getStringExtra(LaunchContract.RPG_MAKER_MOD_GAME_ID))
            if (engine == EngineType.TYRANO || engine == EngineType.VN || engine == EngineType.WEB_OTHER) {
                assertTrue("$engine port present", intent.hasExtra(LaunchContract.WEB_SHELL_PORT))
                assertEquals("$engine port", settings.webShellPort, intent.getIntExtra(LaunchContract.WEB_SHELL_PORT, Int.MIN_VALUE))
                assertFalse("$engine rpgVersion", intent.hasExtra(LaunchContract.RPG_MAKER_VERSION))
            } else {
                assertTrue("$engine rpgVersion present", intent.hasExtra(LaunchContract.RPG_MAKER_VERSION))
                assertEquals("$engine rpgVersion", "v2", intent.getStringExtra(LaunchContract.RPG_MAKER_VERSION))
                assertBooleanExtra(intent, LaunchContract.RPG_LEGACY_RENDERER, settings.rpgLegacyRenderer, "$engine defaults")
                assertBooleanExtra(intent, LaunchContract.RPG_STEAM_COMPAT, settings.rpgSteamCompat, "$engine defaults")
                if (engine == EngineType.RPG_MZ) {
                    assertTrue("$engine effekseer present", intent.hasExtra(LaunchContract.RPG_EFFEKSEER_MODE))
                    assertEquals("$engine effekseer", settings.rpgEffekseerMode, intent.getStringExtra(LaunchContract.RPG_EFFEKSEER_MODE))
                    assertBooleanExtra(intent, LaunchContract.RPG_AUDIO_STREAMING, settings.rpgAudioStreaming, "$engine defaults")
                } else {
                    assertFalse("$engine effekseer absent", intent.hasExtra(LaunchContract.RPG_EFFEKSEER_MODE))
                    assertFalse("$engine audio absent", intent.hasExtra(LaunchContract.RPG_AUDIO_STREAMING))
                }
            }
        }
    }

    @Test
    fun webScopedSaveRootUsesExternalSaveTyranoPathOnlyWhenScoped() {
        val path = dir("web-scoped").absolutePath
        val external = File(root, "web-external").apply { mkdirs() }
        val externalContext = contextWithExternal(external)
        val noExternalContext = contextWithExternal(null)

        for (engine in listOf(
            EngineType.TYRANO,
            EngineType.VN,
            EngineType.WEB_OTHER,
            EngineType.RPG_MV,
            EngineType.RPG_MZ,
        )) {
            val game = game(engine)
            val adapter = BuiltinEngineRegistry.migrated.getValue(engine)
            val base = resolveSettings(game, path)
            val scopedSettings = base.copy(
                webScopedSaveDir = true,
                rpgMvVersion = "v2",
                rpgMzVersion = "v2",
            )
            val expected = File(
                File(File(external, "save"), "tyrano"),
                GamePathUtils.safeSaveName(path),
            ).absolutePath

            val scoped = adapter.buildIntent(externalContext, path, game, scopedSettings)
            assertBooleanExtra(scoped, LaunchContract.SCOPED_SAVE_DIR, true, "$engine scoped")
            assertEquals("$engine scoped root", expected, scoped.getStringExtra(LaunchContract.SCOPED_SAVE_ROOT))

            val unavailable = adapter.buildIntent(noExternalContext, path, game, scopedSettings)
            assertBooleanExtra(unavailable, LaunchContract.SCOPED_SAVE_DIR, true, "$engine no external")
            assertFalse("$engine no external root", unavailable.hasExtra(LaunchContract.SCOPED_SAVE_ROOT))

            val nonScoped = adapter.buildIntent(
                externalContext,
                path,
                game,
                scopedSettings.copy(webScopedSaveDir = false),
            )
            assertBooleanExtra(nonScoped, LaunchContract.SCOPED_SAVE_DIR, false, "$engine non-scoped")
            assertFalse("$engine non-scoped root", nonScoped.hasExtra(LaunchContract.SCOPED_SAVE_ROOT))
        }
    }

    @Test
    fun failedSaveRootAndCancelledDispatchLeaveTheOldHostUntouched() = runBlocking {
        val events = mutableListOf<String>()
        val failure = dispatchRpg(events, failSaveRoot = true)
        assertTrue(failure is LaunchResult.Failure.StartFailed)
        assertEquals(listOf("save-root"), events)

        events.clear()
        assertTrue(dispatchRpg(events, failAttach = true) is LaunchResult.Failure.StartFailed)
        assertEquals(listOf("save-root", "attach"), events)

        events.clear()
        try {
            coroutineScope { dispatchRpg(events, cancelAfterBuild = true) }
            throw AssertionError("Launch cancellation was swallowed")
        } catch (_: CancellationException) {
            assertFalse(events.contains("replacement"))
            assertFalse(events.contains("start"))
            assertFalse(events.contains("complete"))
            assertTrue(events.contains("attach"))
            assertTrue(events.contains("save-root"))
        }
    }

    @Test
    fun replacementChecksOnlyTheOppositeSessionImmediatelyBeforeDispatch() = runBlocking {
        val events = mutableListOf<String>()
        assertEquals(LaunchResult.Success, dispatchRpg(events))
        assertEquals(listOf("save-root", "attach", "replacement", "start", "complete"), events)
        events.clear()
        assertEquals(LaunchResult.Success, dispatchRpg(events, otherGame = true))
        assertEquals(listOf("save-root", "attach", "start", "complete"), events)
    }

    @Test
    fun replacementFollowsTyranoTargetWhenMvFallsBackToWebHost() = runBlocking {
        val events = mutableListOf<String>()
        assertEquals(LaunchResult.Success, dispatchRpg(events, version = "v0"))
        assertEquals(listOf("save-root", "attach", "replacement", "start", "complete"), events)
    }

    private suspend fun dispatchRpg(
        events: MutableList<String>,
        failSaveRoot: Boolean = false,
        failAttach: Boolean = false,
        cancelAfterBuild: Boolean = false,
        otherGame: Boolean = false,
        version: String = "v2",
    ): LaunchResult {
        val path = dir("game").absolutePath
        val game = game(EngineType.RPG_MV)
        val settings = resolveSettings(game, path).copy(webScopedSaveDir = true, rpgMvVersion = version)
        val targetIsRpgMaker = version != "v0"
        val isolated = object : ContextWrapper(app) {
            override fun getFilesDir(): File = root
            override fun getExternalFilesDir(type: String?): File {
                events += "save-root"
                if (failSaveRoot) throw IllegalStateException("storage unavailable")
                return root
            }

            // Matching sessions reach the process lookup. Never expose the real process list.
            override fun getSystemService(name: String): Any? {
                if (name != Context.ACTIVITY_SERVICE) return super.getSystemService(name)
                events += "replacement"
                return null
            }
        }
        val registeredHost = if (targetIsRpgMaker) {
            EngineSessionRegistry.HOST_TYRANO
        } else {
            EngineSessionRegistry.HOST_RPGMAKER
        }
        EngineSessionRegistry.record(isolated, registeredHost, if (otherGame) root.path else path)
        val expectedTarget = if (targetIsRpgMaker) RpgMakerActivity::class.java else TyranoActivity::class.java
        return dispatchBuiltinLaunch(
            context = isolated,
            game = game,
            settings = settings,
            diagnostics = null,
            cmvsToken = null,
            onDispatched = {},
            buildIntent = {
                val built = rpgMvAdapter.buildDispatchIntent(isolated, game, path, settings)
                if (cancelAfterBuild) currentCoroutineContext().cancel()
                built
            },
            classifyFailure = { LaunchResult.Failure.StartFailed(it.message) },
            complete = { events += "complete"; LaunchResult.Success },
            nextSessionOrder = { _, time ->
                events += "attach"
                if (failAttach) error("session unavailable")
                time
            },
            startActivity = { _, intent ->
                assertEquals(expectedTarget.name, intent.component?.className)
                events += "start"
            },
        )
    }

    private fun assertBooleanExtra(intent: Intent, key: String, expected: Boolean, label: String = "") {
        assertTrue("$label missing $key", intent.hasExtra(key))
        assertEquals("$label $key", expected, intent.getBooleanExtra(key, !expected))
    }

    private fun contextWithExternal(external: File?): Context = object : ContextWrapper(app) {
        override fun getExternalFilesDir(type: String?): File? = external
    }

    private fun dir(name: String): File = File(root, "$name-${UUID.randomUUID()}").apply {
        check(mkdirs() || isDirectory) { "fixture directory was not created" }
    }

    private fun game(engine: EngineType) = ScanGame(
        title = "Fixture",
        uri = "content://builtin-web-fixture/${engine.name}/${UUID.randomUUID()}",
        engine = engine,
        launchTarget = "fixture-target",
    )

    private fun resolveSettings(game: ScanGame, path: String): ResolvedEngineSettings =
        EngineSettingsResolver.resolve(app, game, path)
}
