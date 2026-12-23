package com.tyranor.next.core.engine.builtin

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.core.engine.EnginePrefs
import com.core.engine.LaunchContract
import com.core.nativeplugin.NativeRuntimePack
import com.core.xsys35.Xs35Activity
import com.core.xsys4.Xs4Activity
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.launch.LaunchResult
import com.tyranor.next.core.game.launch.Xs4Preflight
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.model.Xs35Paths
import com.tyranor.next.core.game.model.Xs4Paths
import com.tyranor.next.core.settings.EngineSettingsResolver
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.ResolvedEngineSettings
import com.tyranor.next.core.settings.Xs4AdvancedSettings
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the real System35 and System4 launch Intents and launch preparation without starting a host. */
@RunWith(AndroidJUnit4::class)
class BuiltinXs35Xs4ContractDeviceTest {
    private val app: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(app.cacheDir, "builtin-xs-${UUID.randomUUID()}")

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    @Test
    fun xs35PlanAndIntentUseEffectiveDirectoryWhileHashUsesRawPath() {
        val normal = dir("xs35-normal").apply { File(this, "SA.ALD").writeBytes(ByteArray(0)) }
        val gamedataRoot = dir("xs35-gamedata")
        val gamedata = File(gamedataRoot, "GAMEDATA").apply { mkdirs() }
        File(gamedata, "SA.ALD").writeBytes(ByteArray(0))

        val plan = requireNotNull(BuiltinEngineRegistry.resolve(EngineType.XSYS35))
        assertEquals(Xs35Activity::class.java, plan.activity)
        assertEquals(NativeRuntimePack.PACK_XSYSTEM, plan.pack)
        assertFalse(plan.optionalPack)

        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.XSYS35)
        for ((fixtureRoot, expectedEffective) in listOf(normal to normal, gamedataRoot to gamedata)) {
            val path = fixtureRoot.absolutePath
            val game = game(EngineType.XSYS35)
            val settings = resolveSettings(game, path).copy(xs35ScopedSaveDir = false)
            val intent = adapter.buildIntent(app, path, game, settings)
            assertEquals(ComponentName(app, Xs35Activity::class.java), intent.component)
            for (key in listOf(
                LaunchContract.PATH,
                LaunchContract.GAME_PATH,
                LaunchContract.PROJECT_ROOT,
                LaunchContract.GAME_DIR,
            )) {
                assertEquals("$key effectiveDir", expectedEffective.absolutePath, intent.getStringExtra(key))
            }
            assertEquals(game.uri, intent.getStringExtra(LaunchContract.ROOT_URI))
            assertEquals(game.launchTarget, intent.getStringExtra(LaunchContract.LAUNCH_TARGET))
            assertEquals(LaunchContract.LAUNCH_MODE_XSYS35, intent.getStringExtra(LaunchContract.LAUNCH_MODE))
            assertEquals(Integer.toHexString(path.hashCode()), intent.getStringExtra(LaunchContract.XS35_PATH_HASH))
            assertEquals(File(expectedEffective, "save").absolutePath, intent.getStringExtra(LaunchContract.XS35_SAVE_DIR))
            assertTrue(intent.hasExtra(LaunchContract.XS35_SCOPED_SAVE_DIR))
            assertFalse(intent.getBooleanExtra(LaunchContract.XS35_SCOPED_SAVE_DIR, true))
        }
    }

    @Test
    fun xs35RendererAndBooleanOptionsPreserveExplicitValues() {
        val fixture = dir("xs35-options")
        val path = fixture.absolutePath
        val game = game(EngineType.XSYS35)
        val base = resolveSettings(game, path).copy(xs35ScopedSaveDir = false)
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.XSYS35)

        val auto = adapter.buildIntent(app, path, game, base.copy(xs35Renderer = EngineSettingsStore.XSYS35_RENDERER_AUTO))
        assertFalse(auto.hasExtra(LaunchContract.XS35_RENDERER))
        for (renderer in listOf(
            EngineSettingsStore.XSYS35_RENDERER_OPENGL,
            EngineSettingsStore.XSYS35_RENDERER_SOFTWARE,
            " Custom ",
        )) {
            val intent = adapter.buildIntent(app, path, game, base.copy(xs35Renderer = renderer))
            assertEquals(renderer, intent.getStringExtra(LaunchContract.XS35_RENDERER))
        }

        for ((integerScale, muteUnfocus) in listOf(
            false to false,
            true to true,
            true to false,
            false to true,
        )) {
            val intent = adapter.buildIntent(
                app,
                path,
                game,
                base.copy(xs35IntegerScale = integerScale, xs35MuteUnfocus = muteUnfocus),
            )
            assertTrue(intent.hasExtra(LaunchContract.XS35_INTEGER_SCALE))
            assertEquals(integerScale, intent.getBooleanExtra(LaunchContract.XS35_INTEGER_SCALE, !integerScale))
            assertTrue(intent.hasExtra(LaunchContract.XS35_MUTE_UNFOCUS))
            assertEquals(muteUnfocus, intent.getBooleanExtra(LaunchContract.XS35_MUTE_UNFOCUS, !muteUnfocus))
        }
    }

    @Test
    fun xs35ScopedSaveDirPrepareLaunchAndFailures() {
        val fixture = dir("xs35-save")
        val path = fixture.absolutePath
        val game = game(EngineType.XSYS35)
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.XSYS35)
        val external = File(root, "xs35-external")
        val scopedContext = contextWithExternal(external)
        val expectedScoped = Xs35Paths.scopedSaveDir(external, path)
        assertFalse(expectedScoped.exists())

        val scopedSettings = resolveSettings(game, path).copy(xs35ScopedSaveDir = true)
        val scopedIntent = adapter.buildIntent(scopedContext, path, game, scopedSettings)
        assertEquals(expectedScoped.absolutePath, scopedIntent.getStringExtra(LaunchContract.XS35_SAVE_DIR))
        assertTrue(scopedIntent.getBooleanExtra(LaunchContract.XS35_SCOPED_SAVE_DIR, false))
        assertNull(prepareFailure(adapter, scopedContext, game, path, scopedSettings))
        assertTrue(expectedScoped.isDirectory)

        val unavailable = prepareFailure(adapter, noExternal(), game, path, scopedSettings)
        assertEquals(LaunchResult.Failure.Xs35SaveDirUnavailable(null), unavailable)
        assertThrows(IllegalStateException::class.java) {
            adapter.buildIntent(noExternal(), path, game, scopedSettings)
        }

        val nonScopedFixture = dir("xs35-game-save")
        val nonScopedPath = nonScopedFixture.absolutePath
        val nonScopedSettings = resolveSettings(game, nonScopedPath).copy(xs35ScopedSaveDir = false)
        val expectedGameSave = File(nonScopedFixture, "save")
        assertFalse(expectedGameSave.exists())
        assertNull(prepareFailure(adapter, app, game, nonScopedPath, nonScopedSettings))
        assertTrue(expectedGameSave.isDirectory)
        val nonScopedIntent = adapter.buildIntent(app, nonScopedPath, game, nonScopedSettings)
        assertEquals(expectedGameSave.absolutePath, nonScopedIntent.getStringExtra(LaunchContract.XS35_SAVE_DIR))
        assertFalse(nonScopedIntent.getBooleanExtra(LaunchContract.XS35_SCOPED_SAVE_DIR, true))

        val blockedFixture = dir("xs35-blocked-save")
        val blockedSave = File(blockedFixture, "save").apply { writeText("blocked") }
        val blockedSettings = resolveSettings(game, blockedFixture.absolutePath).copy(xs35ScopedSaveDir = false)
        val blocked = prepareFailure(adapter, app, game, blockedFixture.absolutePath, blockedSettings)
        assertEquals(LaunchResult.Failure.Xs35SavePathNotDirectory(blockedSave.absolutePath), blocked)
    }

    @Test
    fun xs35TitleFeedbackRegistrationIsDeferredToBeforeDispatch() {
        val path = File(root, "xs35-prefs-${UUID.randomUUID()}").apply { mkdirs() }.path
        val game = game(EngineType.XSYS35)
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.XSYS35)
        val settings = resolveSettings(game, path).copy(xs35ScopedSaveDir = false)
        val prefs = app.getSharedPreferences(EnginePrefs.APP_PREFS, Context.MODE_PRIVATE)
        val hash = Integer.toHexString(path.hashCode())
        val uriKey = EnginePrefs.KEY_XSYS35_URI_PREFIX + hash
        val titleKey = EnginePrefs.KEY_XSYS35_DEFAULT_TITLE_PREFIX + hash
        prefs.edit().remove(uriKey).remove(titleKey).commit()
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
            prefs.edit().remove(uriKey).remove(titleKey).commit()
        }
    }

    @Test
    fun xs4PlanAndIntentCoverPathAliasesEntryOptionsAndSaveDir() {
        val gameRoot = dir("xs4-game")
        File(gameRoot, "System40.ini").writeText("GameName = \"Fixture\"\nSaveFolder = \"MySaves\"\n")
        File(gameRoot, "AliceStart.ini").writeText("GameName = \"Alice\"\nSaveFolder = \"AliceSaves\"\n")
        val path = "${gameRoot.absolutePath}/"
        val game = game(EngineType.XSYS4)
        val settings = resolveSettings(game, path).copy(
            xs4ScopedSaveDir = false,
            xs4Encoding = "gbk",
            xs4FontGothicPath = "/fonts/gothic.ttf",
            xs4FontMinchoPath = "/fonts/mincho.ttf",
            xs4Joypad = "on",
        )

        val plan = requireNotNull(BuiltinEngineRegistry.resolve(EngineType.XSYS4))
        assertEquals(Xs4Activity::class.java, plan.activity)
        assertEquals(NativeRuntimePack.PACK_XSYSTEM, plan.pack)
        assertFalse(plan.optionalPack)

        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.XSYS4)
        val intent = adapter.buildIntent(app, path, game, settings)
        assertEquals(ComponentName(app, Xs4Activity::class.java), intent.component)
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
        assertEquals(LaunchContract.LAUNCH_MODE_XSYS4, intent.getStringExtra(LaunchContract.LAUNCH_MODE))
        assertFalse(intent.hasExtra(LaunchContract.XS4_ENTRY))
        assertEquals("gbk", intent.getStringExtra(LaunchContract.XS4_ENCODING))
        assertEquals("/fonts/gothic.ttf", intent.getStringExtra(LaunchContract.XS4_FONT_GOTHIC_PATH))
        assertEquals("/fonts/mincho.ttf", intent.getStringExtra(LaunchContract.XS4_FONT_MINCHO_PATH))
        assertEquals("on", intent.getStringExtra(LaunchContract.XS4_JOYPAD))
        assertEquals(File(gameRoot, "MySaves").absolutePath, intent.getStringExtra(LaunchContract.XS4_SAVE_DIR))
        assertTrue(intent.hasExtra(LaunchContract.XS4_SCOPED_SAVE_DIR))
        assertFalse(intent.getBooleanExtra(LaunchContract.XS4_SCOPED_SAVE_DIR, true))

        val withEntry = game.copy(launchFile = "AliceStart.ini")
        val entryIntent = adapter.buildIntent(app, path, withEntry, settings)
        assertEquals("AliceStart.ini", entryIntent.getStringExtra(LaunchContract.XS4_ENTRY))
        assertEquals(File(gameRoot, "AliceSaves").absolutePath, entryIntent.getStringExtra(LaunchContract.XS4_SAVE_DIR))

        val defaults = resolveSettings(game, path).copy(
            xs4ScopedSaveDir = false,
            xs4Encoding = EngineSettingsStore.XSYS4_ENCODING_AUTO,
            xs4FontGothicPath = "",
            xs4FontMinchoPath = "",
            xs4Joypad = EngineSettingsStore.XSYS4_JOYPAD_AUTO,
        )
        val defaultIntent = adapter.buildIntent(app, path, game, defaults)
        assertTrue(defaultIntent.hasExtra(LaunchContract.XS4_ENCODING))
        assertEquals(EngineSettingsStore.XSYS4_ENCODING_AUTO, defaultIntent.getStringExtra(LaunchContract.XS4_ENCODING))
        assertTrue(defaultIntent.hasExtra(LaunchContract.XS4_FONT_GOTHIC_PATH))
        assertEquals("", defaultIntent.getStringExtra(LaunchContract.XS4_FONT_GOTHIC_PATH))
        assertTrue(defaultIntent.hasExtra(LaunchContract.XS4_FONT_MINCHO_PATH))
        assertEquals("", defaultIntent.getStringExtra(LaunchContract.XS4_FONT_MINCHO_PATH))
        assertTrue(defaultIntent.hasExtra(LaunchContract.XS4_JOYPAD))
        assertEquals(EngineSettingsStore.XSYS4_JOYPAD_AUTO, defaultIntent.getStringExtra(LaunchContract.XS4_JOYPAD))
    }

    @Test
    fun xs4ScopedSaveDirAndAdvancedOptionsPreserveOmittedWrittenAndDelayOrder() {
        val gameRoot = dir("xs4-options")
        File(gameRoot, "System40.ini").writeText("GameName = \"Fixture\"\nSaveFolder = \"MySaves\"\n")
        val path = "${gameRoot.absolutePath}/"
        val game = game(EngineType.XSYS4)
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.XSYS4)
        val external = File(root, "xs4-external")
        val scopedContext = contextWithExternal(external)
        val expectedScoped = Xs4Paths.scopedSaveDir(external, path)
        assertFalse(expectedScoped.exists())

        val scopedSettings = resolveSettings(game, path).copy(xs4ScopedSaveDir = true)
        val scopedIntent = adapter.buildIntent(scopedContext, path, game, scopedSettings)
        assertEquals(expectedScoped.absolutePath, scopedIntent.getStringExtra(LaunchContract.XS4_SAVE_DIR))
        assertTrue(scopedIntent.getBooleanExtra(LaunchContract.XS4_SCOPED_SAVE_DIR, false))

        val base = resolveSettings(game, path).copy(
            xs4ScopedSaveDir = false,
            xs4MsgskipDelay = 0,
            xs4Advanced = Xs4AdvancedSettings(),
        )
        val defaultIntent = adapter.buildIntent(app, path, game, base)
        for (key in listOf(
            LaunchContract.XS4_GOTHIC_INDEX,
            LaunchContract.XS4_MINCHO_INDEX,
            LaunchContract.XS4_FNL_PATH,
            LaunchContract.XS4_FONT_SCALE,
            LaunchContract.XS4_PROPORTIONAL,
            LaunchContract.XS4_SAVE_FORMAT,
            LaunchContract.XS4_MSGSKIP_DELAY,
        )) {
            assertFalse("$key should be omitted", defaultIntent.hasExtra(key))
        }
        assertTrue(defaultIntent.hasExtra(LaunchContract.XS4_ECHO_MESSAGE))
        assertFalse(defaultIntent.getBooleanExtra(LaunchContract.XS4_ECHO_MESSAGE, true))

        val advanced = Xs4AdvancedSettings(
            gothicIndex = 3,
            minchoIndex = 7,
            fnlPath = "/fonts/fnl.fnl",
            fontScale = 1.25f,
            proportional = false,
            saveFormat = "rsm",
            messageDelay = null,
            echoMessage = true,
        )
        val fullIntent = adapter.buildIntent(app, path, game, base.copy(xs4Advanced = advanced, xs4MsgskipDelay = 240))
        assertEquals(3, fullIntent.getIntExtra(LaunchContract.XS4_GOTHIC_INDEX, -1))
        assertEquals(7, fullIntent.getIntExtra(LaunchContract.XS4_MINCHO_INDEX, -1))
        assertEquals("/fonts/fnl.fnl", fullIntent.getStringExtra(LaunchContract.XS4_FNL_PATH))
        assertEquals(1.25f, fullIntent.getFloatExtra(LaunchContract.XS4_FONT_SCALE, 0f), 0.0001f)
        assertTrue(fullIntent.hasExtra(LaunchContract.XS4_PROPORTIONAL))
        assertFalse(fullIntent.getBooleanExtra(LaunchContract.XS4_PROPORTIONAL, true))
        assertEquals("rsm", fullIntent.getStringExtra(LaunchContract.XS4_SAVE_FORMAT))
        assertTrue(fullIntent.getBooleanExtra(LaunchContract.XS4_ECHO_MESSAGE, false))
        assertEquals(240, fullIntent.getIntExtra(LaunchContract.XS4_MSGSKIP_DELAY, -1))

        val proportionalTrue = adapter.buildIntent(
            app,
            path,
            game,
            base.copy(xs4Advanced = advanced.copy(proportional = true)),
        )
        assertTrue(proportionalTrue.getBooleanExtra(LaunchContract.XS4_PROPORTIONAL, false))

        val priority = adapter.buildIntent(
            app,
            path,
            game,
            base.copy(xs4Advanced = advanced.copy(messageDelay = 120), xs4MsgskipDelay = 240),
        )
        assertEquals(120, priority.getIntExtra(LaunchContract.XS4_MSGSKIP_DELAY, -1))

        val zeroDelay = adapter.buildIntent(
            app,
            path,
            game,
            base.copy(xs4Advanced = Xs4AdvancedSettings(echoMessage = true), xs4MsgskipDelay = 0),
        )
        assertFalse(zeroDelay.hasExtra(LaunchContract.XS4_MSGSKIP_DELAY))
    }

    @Test
    fun xs4PrepareLaunchRejectsMissingIniAndCreatesSaveDirForValidIni() {
        val adapter = BuiltinEngineRegistry.migrated.getValue(EngineType.XSYS4)
        val game = game(EngineType.XSYS4)

        val missingRoot = dir("xs4-missing-ini")
        val missingPath = missingRoot.absolutePath
        val missingSettings = resolveSettings(game, missingPath).copy(xs4ScopedSaveDir = false)
        val missing = prepareFailure(adapter, app, game, missingPath, missingSettings)
        assertEquals(LaunchResult.Failure.Xs4IniMissing, missing)
        assertFalse(File(missingRoot, "SaveData").exists())

        val validRoot = dir("xs4-valid-ini")
        File(validRoot, "System40.ini").writeText("GameName = \"Fixture\"\nSaveFolder = \"Saves\"\n")
        val validPath = validRoot.absolutePath
        val validSettings = resolveSettings(game, validPath).copy(xs4ScopedSaveDir = false)
        val expectedSaveDir = File(validRoot, "Saves")
        val valid = prepareFailure(adapter, app, game, validPath, validSettings)
        if (deviceHasGles3()) {
            assertNull(valid)
            assertTrue(expectedSaveDir.isDirectory)
        } else {
            assertEquals(LaunchResult.Failure.Xs4Gles3Required, valid)
            assertFalse(expectedSaveDir.exists())
        }

        val blockedRoot = dir("xs4-blocked-save")
        File(blockedRoot, "System40.ini").writeText("SaveFolder = \"Saves\"\n")
        val blockedSave = File(blockedRoot, "Saves").apply { writeText("blocked") }
        val blockedSettings = resolveSettings(game, blockedRoot.absolutePath).copy(xs4ScopedSaveDir = false)
        val blocked = prepareFailure(adapter, app, game, blockedRoot.absolutePath, blockedSettings)
        if (deviceHasGles3()) {
            assertEquals(LaunchResult.Failure.Xs4SavePathNotDirectory(blockedSave.absolutePath), blocked)
        } else {
            assertEquals(LaunchResult.Failure.Xs4Gles3Required, blocked)
        }

        val scopedSettings = resolveSettings(game, validPath).copy(xs4ScopedSaveDir = true)
        val scoped = prepareFailure(adapter, noExternal(), game, validPath, scopedSettings)
        if (deviceHasGles3()) {
            assertEquals(LaunchResult.Failure.Xs4SaveDirUnavailable(null), scoped)
        } else {
            assertEquals(LaunchResult.Failure.Xs4Gles3Required, scoped)
        }
        assertThrows(IllegalStateException::class.java) {
            adapter.buildIntent(noExternal(), validPath, game, scopedSettings)
        }
    }

    private fun prepareFailure(
        adapter: BuiltinEngineAdapter,
        context: Context,
        game: ScanGame,
        path: String,
        settings: ResolvedEngineSettings,
    ): LaunchResult.Failure? {
        val prepared = runBlocking { adapter.prepareLaunch(context, game, path, settings) }
        assertNull("prepareLaunch must not issue a CMVS token for ${adapter.engine}", prepared.dispatchToken)
        return prepared.failure
    }

    private fun contextWithExternal(external: File): Context = object : ContextWrapper(app) {
        override fun getExternalFilesDir(type: String?): File? = external
    }

    private fun noExternal(): Context = object : ContextWrapper(app) {
        override fun getExternalFilesDir(type: String?): File? = null
    }

    private fun dir(name: String): File = File(root, "$name-${UUID.randomUUID()}").apply {
        check(mkdirs() || isDirectory) { "fixture directory was not created" }
    }

    private fun game(engine: EngineType, launchFile: String? = null) = ScanGame(
        title = "Fixture",
        uri = "content://builtin-fixture/${engine.name}/${UUID.randomUUID()}",
        engine = engine,
        launchTarget = "fixture-target",
        launchFile = launchFile,
    )

    private fun resolveSettings(game: ScanGame, path: String): ResolvedEngineSettings =
        EngineSettingsResolver.resolve(app, game, path)

    private fun deviceHasGles3(): Boolean {
        val version = app.getSystemService(ActivityManager::class.java)
            ?.deviceConfigurationInfo?.reqGlEsVersion
        return Xs4Preflight.hasGles3(version)
    }
}
