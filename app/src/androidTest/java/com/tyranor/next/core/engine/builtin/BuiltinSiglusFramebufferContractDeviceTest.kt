package com.tyranor.next.core.engine.builtin

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.core.engine.EnginePrefs
import com.core.engine.LaunchContract
import com.core.games.FramebufferGameActivity
import com.core.nativeplugin.NativeRuntimePack
import com.core.siglus.SiglusActivity
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.graphics.GraphicsLaunchPolicy
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.settings.EngineSettingsResolver
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.GraphicsAnalyzerPosition
import com.tyranor.next.core.settings.GraphicsCapabilities
import com.tyranor.next.core.settings.GraphicsFamily
import com.tyranor.next.core.settings.GraphicsNode
import com.tyranor.next.core.settings.GraphicsSettings
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the real Siglus and framebuffer launch Intents without starting a host. */
@RunWith(AndroidJUnit4::class)
class BuiltinSiglusFramebufferContractDeviceTest {
    private val app: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(app.cacheDir, "builtin-sf-${UUID.randomUUID()}")

    private val framebufferEngines = listOf(
        EngineType.REALLIVE to "reallive",
        EngineType.AVG32 to "avg32",
        EngineType.UK2 to "uk2",
    )

    @Test
    fun siglusIntentCarriesRawPathAliasesIdentityAndGraphicsPolicyExtras() {
        val path = rawPath("siglus-identity")
        val game = game(EngineType.SIGLUS)
        val settings = EngineSettingsResolver.resolve(app, game, path)
            .copy(siglusGraphics = siglusGraphics(), onsGraphics = otherGraphics(), siglusLanguage = "EN")
        val plan = requireNotNull(BuiltinEngineRegistry.resolve(EngineType.SIGLUS))
        assertEquals(SiglusActivity::class.java, plan.activity)
        assertEquals(NativeRuntimePack.PACK_SIGLUS, plan.pack)
        assertFalse(plan.optionalPack)
        val intent = BuiltinEngineRegistry.migrated.getValue(EngineType.SIGLUS)
            .buildIntent(app, path, game, settings)
        assertEquals(ComponentName(app, SiglusActivity::class.java), intent.component)
        assertPathAndIdentity(intent, path, game)
        assertEquals(LaunchContract.LAUNCH_MODE_SIGLUS, intent.getStringExtra(LaunchContract.LAUNCH_MODE))
        assertEquals(Integer.toHexString(path.hashCode()), intent.getStringExtra(LaunchContract.SIGLUS_PATH_HASH))
        val expectedGraphics = GraphicsLaunchPolicy.extras(
            settings.siglusGraphics,
            GraphicsCapabilities.forRuntime(GraphicsFamily.SIGLUS),
        )
        assertGraphicsExtras(intent, expectedGraphics)
    }

    @Test
    fun siglusLanguageIsOmittedForUnsetValuesAndPreservedVerbatim() {
        val path = rawPath("siglus-language")
        val game = game(EngineType.SIGLUS)
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.SIGLUS)
        val base = EngineSettingsResolver.resolve(app, game, path)
        for (language in listOf("", "   ", "\t\n", EngineSettingsStore.SIGLUS_LANGUAGE_AUTO)) {
            val intent = adapter.buildIntent(app, path, game, base.copy(siglusLanguage = language))
            assertFalse("language=[$language]", intent.hasExtra(LaunchContract.SIGLUS_LANGUAGE))
        }
        for (language in listOf(EngineSettingsStore.SIGLUS_LANGUAGE_EN, " ZH ")) {
            val intent = adapter.buildIntent(app, path, game, base.copy(siglusLanguage = language))
            assertEquals(language, intent.getStringExtra(LaunchContract.SIGLUS_LANGUAGE))
        }
    }

    @Test
    fun siglusBuildIntentDefersTitleFeedbackPrefsToBeforeDispatch() {
        val path = rawPath("siglus-prefs-${UUID.randomUUID()}")
        val game = game(EngineType.SIGLUS)
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.SIGLUS)
        val settings = EngineSettingsResolver.resolve(app, game, path)
        val prefs = app.getSharedPreferences(EnginePrefs.APP_PREFS, Context.MODE_PRIVATE)
        val hash = Integer.toHexString(path.hashCode())
        val uriKey = EnginePrefs.KEY_SIGLUS_URI_PREFIX + hash
        val titleKey = EnginePrefs.KEY_SIGLUS_DEFAULT_TITLE_PREFIX + hash
        prefs.edit().remove(uriKey).remove(titleKey).apply()
        try {
            adapter.buildIntent(app, path, game, settings)
            assertFalse(prefs.contains(uriKey))
            assertNull(prefs.getString(uriKey, null))
            assertFalse(prefs.contains(titleKey))
            assertNull(prefs.getString(titleKey, null))
            adapter.beforeDispatch(app, game, path, settings)
            assertEquals(game.uri, prefs.getString(uriKey, null))
            assertEquals(File(path).name, prefs.getString(titleKey, null))
        } finally {
            prefs.edit().remove(uriKey).remove(titleKey).apply()
        }
    }

    @Test
    fun framebufferRoutesResolveDistinctPlansAndCarryContractExtras() {
        val path = rawPath("framebuffer-identity")
        val siglusGraphics = siglusGraphics()
        val onsGraphics = otherGraphics()
        for ((engine, tag) in framebufferEngines) {
            val plan = requireNotNull(BuiltinEngineRegistry.resolve(engine))
            assertEquals("$engine activity", FramebufferGameActivity::class.java, plan.activity)
            assertEquals("$engine pack", NativeRuntimePack.PACK_SIGLUS, plan.pack)
            assertEquals("$engine tag", tag, plan.discriminator)
            assertFalse("$engine optional", plan.optionalPack)
            val game = game(engine)
            val settings = EngineSettingsResolver.resolve(app, game, path).copy(
                siglusGraphics = siglusGraphics,
                onsGraphics = onsGraphics,
                fbNls = "GBK",
            )
            val intent = BuiltinEngineRegistry.migrated.getValue(engine)
                .buildIntent(app, path, game, settings)
            assertEquals(ComponentName(app, FramebufferGameActivity::class.java), intent.component)
            assertPathAndIdentity(intent, path, game)
            assertEquals(LaunchContract.LAUNCH_MODE_FRAMEBUFFER, intent.getStringExtra(LaunchContract.LAUNCH_MODE))
            assertEquals(tag, intent.getStringExtra(LaunchContract.GAMES_ENGINE))
            assertEquals("GBK", intent.getStringExtra(LaunchContract.GAMES_NLS))
            val expectedGraphics = requireNotNull(
                GraphicsLaunchPolicy.launchedExtras(engine, settings.siglusGraphics, settings.onsGraphics),
            )
            assertGraphicsExtras(intent, expectedGraphics)
        }
    }

    @Test
    fun framebufferNlsIsOmittedForBlankAutoAndPreservedOtherwise() {
        val path = rawPath("framebuffer-nls")
        for ((engine, _) in framebufferEngines) {
            val game = game(engine)
            val base = EngineSettingsResolver.resolve(app, game, path)
            val adapter = BuiltinEngineRegistry.migrated.getValue(engine)
            for (nls in listOf("", "   ", "\t\n", EngineSettingsStore.FB_NLS_AUTO)) {
                val intent = adapter.buildIntent(app, path, game, base.copy(fbNls = nls))
                assertFalse("$engine nls=[$nls]", intent.hasExtra(LaunchContract.GAMES_NLS))
            }
            for (nls in listOf("GBK", " Big5 ")) {
                val intent = adapter.buildIntent(app, path, game, base.copy(fbNls = nls))
                assertEquals("$engine nls=[$nls]", nls, intent.getStringExtra(LaunchContract.GAMES_NLS))
            }
        }
    }

    private fun rawPath(label: String): String = "${root.path}/$label/nested/../Fixture/"

    private fun game(engine: EngineType) = ScanGame(
        title = "Fixture",
        uri = "content://builtin-fixture/${engine.name}/${UUID.randomUUID()}",
        engine = engine,
        launchTarget = "fixture-target",
    )

    private fun assertPathAndIdentity(intent: Intent, path: String, game: ScanGame) {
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
    }

    private fun siglusGraphics() = GraphicsSettings(
        enabled = true,
        chain = listOf(GraphicsNode("m"), GraphicsNode("deblur", false), GraphicsNode("lanczos")),
        analyzer = true,
        refreshIntervalMs = 500,
        analyzerPosition = GraphicsAnalyzerPosition.BOTTOM,
    )

    private fun otherGraphics() = GraphicsSettings(
        enabled = false,
        chain = listOf(GraphicsNode("s")),
        analyzer = false,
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
}