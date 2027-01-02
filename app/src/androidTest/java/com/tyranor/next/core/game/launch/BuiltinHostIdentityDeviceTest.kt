package com.tyranor.next.core.game.launch

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.core.engine.LaunchContract
import com.core.fvp.FvpActivity
import com.core.games.FramebufferGameActivity
import com.core.ocs2.Ocs2Activity
import com.core.rpgmaker.RpgMakerActivity
import com.core.sena.SenaActivity
import com.core.tyrano.TyranoActivity
import com.core.xsys4.Xs4AuditActivity
import com.core.xsys4.Xs4ManualActivity
import com.ies_net.artemis.VideoViewActivity
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.builtin.BuiltinEngineRegistry
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.playtime.GamePlaytimeRuntime
import com.tyranor.next.core.settings.EngineSettingsResolver
import com.tyranor.next.core.settings.ResolvedEngineSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.FutureTask

/** Debug-only contract checks. No Activity lifecycle, native initialization or game dispatch. */
@RunWith(AndroidJUnit4::class)
class BuiltinHostIdentityDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val root = File(app.cacheDir, "builtin-route-${UUID.randomUUID()}")

    // buildWebIntent consults the opposite host's session. Never expose real sessions or processes.
    private val isolated = object : ContextWrapper(app) {
        override fun getFilesDir(): File = root
        override fun getSystemService(name: String): Any? =
            if (name == Context.ACTIVITY_SERVICE) null else super.getSystemService(name)
    }

    @Test
    fun runtimePackSelectionMatchesEveryBuiltinEngineAndBothKirikiriKernels() {
        // Literal pack IDs pin the asset contract independently of production pack constants.
        val expected = mapOf<EngineType, List<String>>(
            EngineType.KIRIKIRI to emptyList(),
            EngineType.ONS to listOf("ijk"),
            EngineType.ARTEMIS to listOf("ijk"),
            EngineType.TYRANO to emptyList(),
            EngineType.VN to emptyList(),
            EngineType.WEB_OTHER to emptyList(),
            EngineType.RPG_MV to emptyList(),
            EngineType.RPG_MZ to emptyList(),
            EngineType.SIGLUS to listOf("siglus"),
            EngineType.REALLIVE to listOf("siglus"),
            EngineType.AVG32 to listOf("siglus"),
            EngineType.UK2 to listOf("siglus"),
            EngineType.FVP to listOf("fvp"),
            EngineType.SOFTPAL to listOf("sena"),
            EngineType.ETHORNELL to listOf("ethornell"),
            EngineType.CMVS to listOf("cmvs"),
            EngineType.XSYS35 to listOf("xsystem"),
            EngineType.XSYS4 to listOf("xsystem"),
            EngineType.SYSTEMNNN to listOf("systemnnn"),
            EngineType.CATSYSTEM2 to listOf("ocs2"),
            EngineType.MKXP_Z to listOf("mkxp"),
        )
        assertEquals(21, expected.size)
        for ((engine, packs) in expected) {
            val game = ScanGame("Fixture", root.toURI().toString(), engine, "fixture")
            val settings = EngineSettingsResolver.resolve(app, game, root.path)
            for (kernel in listOf("kirikiri2", "krkrwgpu3")) {
                val expectedPacks = if (engine == EngineType.KIRIKIRI && kernel == "krkrwgpu3") {
                    listOf("krkrwgpu3")
                } else packs
                val actual = BuiltinEngineRegistry.runtimePacks(engine, settings.copy(krKernel = kernel))
                    .map { it.id }
                assertEquals("engine=$engine kernel=$kernel", expectedPacks, actual)
            }
        }
    }

    @Test
    fun webVersionsSelectTheExpectedComponentAndKeepTheirGameIdentity() {
        fun checkWeb(engine: EngineType, type: String, version: String, dedicated: Boolean) {
            // The inactive version must select a different host if the wrong preference is read.
            val otherVersion = if (dedicated) "v0" else "v2"
            val intent = build(engine) {
                copy(
                    rpgMvVersion = if (engine == EngineType.RPG_MV) version else otherVersion,
                    rpgMzVersion = if (engine == EngineType.RPG_MZ) version else otherVersion,
                )
            }
            if (dedicated) {
                assertHost(intent, RpgMakerActivity::class.java, ":rpgmaker", engine)
                assertEquals(version, intent.getStringExtra(LaunchContract.RPG_MAKER_VERSION))
            } else {
                assertHost(intent, TyranoActivity::class.java, ":tyrano", engine)
                assertFalse(intent.hasExtra(LaunchContract.RPG_MAKER_VERSION))
            }
            assertEquals(type, intent.getStringExtra(LaunchContract.TYPE))
            assertRejectsMissingOrUnknownTag(intent, LaunchContract.TYPE)
        }

        checkWeb(EngineType.TYRANO, "Tyrano", "v2", false)
        checkWeb(EngineType.VN, "VN", "v2", false)
        checkWeb(EngineType.WEB_OTHER, "WebOther", "v2", false)
        checkWeb(EngineType.RPG_MV, "RPG", "v0", false)
        checkWeb(EngineType.RPG_MV, "RPG", "v1", true)
        checkWeb(EngineType.RPG_MV, "RPG", "v2", true)
        checkWeb(EngineType.RPG_MZ, "RMMZ", "v0", false)
        checkWeb(EngineType.RPG_MZ, "RMMZ", "v1", false)
        checkWeb(EngineType.RPG_MZ, "RMMZ", "v2", true)
    }

    @Test
    fun framebufferIdentityDependsOnTheEngineTag() {
        for ((engine, tag) in listOf(
            EngineType.REALLIVE to "reallive",
            EngineType.AVG32 to "avg32",
            EngineType.UK2 to "uk2",
        )) {
            val intent = build(engine)
            assertHost(intent, FramebufferGameActivity::class.java, ":fbgames", engine)
            assertEquals(tag, intent.getStringExtra(LaunchContract.GAMES_ENGINE))
            assertRejectsMissingOrUnknownTag(intent, LaunchContract.GAMES_ENGINE)
        }
    }

    @Test
    fun fvpAndSenaResolveToSeparateHosts() {
        val fvp = build(EngineType.FVP) { copy(fvpFont = "", fvpSystemFont = false, fvpTextHidpi = false) }
        assertHost(fvp, FvpActivity::class.java, ":fvp", EngineType.FVP)
        assertFalse(fvp.hasExtra(LaunchContract.FVP_FONT_PATH))
        assertFalse(fvp.getBooleanExtra(LaunchContract.FVP_SYSTEM_FONT, true))
        assertFalse(fvp.getBooleanExtra(LaunchContract.FVP_TEXT_HIDPI, true))
        val custom = build(EngineType.FVP) {
            copy(fvpNls = "gbk", fvpFont = "fixture.ttf", fvpSystemFont = false, fvpTextHidpi = true)
        }
        assertEquals("fixture.ttf", custom.getStringExtra(LaunchContract.FVP_FONT_PATH))
        assertEquals("gbk", custom.getStringExtra(LaunchContract.FVP_NLS))
        assertFalse(custom.getBooleanExtra(LaunchContract.FVP_SYSTEM_FONT, true))
        assertTrue(custom.getBooleanExtra(LaunchContract.FVP_TEXT_HIDPI, false))
        assertEquals(root.toURI().toString(), custom.getStringExtra(LaunchContract.ROOT_URI))
        assertEquals("fixture", custom.getStringExtra(LaunchContract.LAUNCH_TARGET))
        val sena = build(EngineType.SOFTPAL) {
            copy(senaNls = "gbk", senaLang = "cn", senaIntegerScale = true, senaDebug = false)
        }
        assertEquals("gbk", sena.getStringExtra(LaunchContract.EXTRA_SENA_NLS))
        assertEquals("cn", sena.getStringExtra(LaunchContract.EXTRA_SENA_LANG))
        assertTrue(sena.getBooleanExtra(LaunchContract.EXTRA_SENA_INTEGER_SCALE, false))
        assertFalse(sena.getBooleanExtra(LaunchContract.EXTRA_SENA_DEBUG, true))
        assertEquals(root.toURI().toString(), sena.getStringExtra(LaunchContract.ROOT_URI))
        assertEquals("fixture", sena.getStringExtra(LaunchContract.LAUNCH_TARGET))
        assertHost(sena, SenaActivity::class.java, ":sena", EngineType.SOFTPAL)
        assertEquals(LaunchContract.LAUNCH_MODE_SOFTPAL, sena.getStringExtra(LaunchContract.LAUNCH_MODE))
        assertEquals(root.canonicalPath, sena.getStringExtra(LaunchContract.PATH))
    }

    @Test
    fun catSystem2ResolvesToBuiltinOcs2HostAndLaunchExtras() {
        val intent = build(EngineType.CATSYSTEM2)
        assertHost(intent, Ocs2Activity::class.java, ":ocs2", EngineType.CATSYSTEM2)
        assertEquals(LaunchContract.LAUNCH_MODE_OCS2, intent.getStringExtra(LaunchContract.LAUNCH_MODE))
        assertEquals(root.path, intent.getStringExtra(LaunchContract.PATH))
        assertEquals(root.path, intent.getStringExtra(LaunchContract.GAME_PATH))
        assertEquals(root.path, intent.getStringExtra(LaunchContract.PROJECT_ROOT))
        assertEquals(root.path, intent.getStringExtra(LaunchContract.GAME_DIR))
        assertEquals(root.toURI().toString(), intent.getStringExtra(LaunchContract.ROOT_URI))
        assertEquals("fixture", intent.getStringExtra(LaunchContract.LAUNCH_TARGET))
        // 令牌由协调器在附加共享 extras 时写入，适配器构建阶段不应预置。
        assertFalse(intent.hasExtra(LaunchContract.OCS2_LAUNCH_TOKEN))
    }

    @Test
    fun onlyArtemisVideoCarriesPlaytimeAmongAuxiliaryActivities() {
        fun checkAuxiliary(cls: Class<out Activity>, suffix: String, expected: EngineType?) {
            assertHost(Intent(app, cls), cls, suffix, expected)
        }
        checkAuxiliary(VideoViewActivity::class.java, ":artemis", EngineType.ARTEMIS)
        checkAuxiliary(Xs4AuditActivity::class.java, ":xsys4audit", null)
        checkAuxiliary(Xs4ManualActivity::class.java, ":xsys4", null)
    }

    // The baseline has no public side-effect-free API for building or recognizing a launch.
    private fun build(
        engine: EngineType,
        configure: ResolvedEngineSettings.() -> ResolvedEngineSettings = { this },
    ): Intent {
        val game = ScanGame("Fixture", root.toURI().toString(), engine, "fixture")
        val settings = EngineSettingsResolver.resolve(app, game, root.path).copy(webScopedSaveDir = false).configure()
        return BuiltinEngineRegistry.migrated.getValue(engine)
            .buildIntent(isolated, root.path, game, settings)
    }

    private fun assertHost(intent: Intent, cls: Class<out Activity>, suffix: String, expected: EngineType?) {
        val component = ComponentName(app, cls)
        assertEquals(component, intent.component)
        val info = requireNotNull(intent.resolveActivityInfo(app.packageManager, 0))
        assertEquals(component.className, info.name)
        assertEquals(app.packageName + suffix, info.processName)
        assertFalse(info.exported)
        assertEquals(expected, playtimeIdentity(intent))
    }

    private fun assertRejectsMissingOrUnknownTag(intent: Intent, key: String) {
        assertNull(playtimeIdentity(Intent(intent).apply { removeExtra(key) }))
        assertNull(playtimeIdentity(Intent(intent).putExtra(key, "unknown")))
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
}
