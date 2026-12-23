package com.tyranor.next.core.game.launch

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.core.engine.GameDataKeyAliases
import com.core.engine.LaunchContract
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.builtin.BuiltinPlaytimeSession
import com.tyranor.next.core.engine.builtin.attachBuiltinSharedExtras
import com.tyranor.next.core.game.model.ScanGame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the shared built-in Intent extras on a real Android Intent without starting a host. */
@RunWith(AndroidJUnit4::class)
class BuiltinLaunchExtrasDeviceTest {
    private val game = ScanGame(
        title = "Fixture",
        uri = "content://builtin-fixture/game",
        engine = EngineType.KIRIKIRI,
        launchTarget = "fixture",
    )

    @Test
    fun prefillAliasesExplicitFalseAndUnsetFieldsRemainIntact() {
        val intent = Intent()
            .putExtra(LaunchContract.PATH, "  /fixture/path  ")
            .putExtra(LaunchContract.GAME_PATH, "")
            .putExtra(LaunchContract.ROOT_URI, "content://stale-root")
            .putExtra(LaunchContract.FVP_SYSTEM_FONT, false)
            .putExtra(LaunchContract.FVP_TEXT_HIDPI, false)
        attachBuiltinSharedExtras(
            intent = intent,
            game = game,
            diagnostics = null,
            cmvsToken = null,
            playtime = null,
        )
        assertEquals("  /fixture/path  ", intent.getStringExtra(LaunchContract.PATH))
        assertEquals("", intent.getStringExtra(LaunchContract.GAME_PATH))
        assertFalse(intent.getBooleanExtra(LaunchContract.FVP_SYSTEM_FONT, true))
        assertFalse(intent.getBooleanExtra(LaunchContract.FVP_TEXT_HIDPI, true))
        assertFalse(intent.hasExtra(LaunchContract.FVP_FONT_PATH))
        assertEquals(game.uri, intent.getStringExtra(LaunchContract.ROOT_URI))
        assertFalse(intent.hasExtra(LaunchContract.CMVS_LAUNCH_TOKEN))
        assertFalse(intent.hasExtra(LaunchContract.PLAYTIME_SESSION_ID))
        assertFalse(intent.hasExtra(LaunchContract.PLAYTIME_SESSION_STARTED_AT))
        assertFalse(intent.hasExtra(LaunchContract.PLAYTIME_SESSION_WALL_STARTED_AT))
    }

    @Test
    fun diagnosticsCmvsTokenAndPlaytimeSessionAreWrittenOnce() {
        val diagnostics = LaunchDiagnostics(game.engine, "LAUNCH")
        val token = "cmvs-token-fixture"
        val playtime = BuiltinPlaytimeSession(
            sessionId = "session-fixture",
            sessionOrder = 42L,
            wallStartedAt = 1_700_000_000_000L,
            dataKey = "data-key-fixture",
        )
        val intent = Intent()
            .putExtra(LaunchContract.ROOT_URI, "content://stale-root")
            .putExtra(LaunchContract.CMVS_LAUNCH_TOKEN, "stale-token")
        attachBuiltinSharedExtras(
            intent = intent,
            game = game,
            diagnostics = diagnostics,
            cmvsToken = token,
            playtime = playtime,
            settingsKey = "settings-key-fixture",
        )
        assertEquals(game.uri, intent.getStringExtra(LaunchContract.ROOT_URI))
        assertEquals(game.engine.name, intent.getStringExtra(LaunchContract.DIAGNOSTIC_ENGINE))
        val launchId = intent.getStringExtra(LaunchContract.DIAGNOSTIC_LAUNCH_ID)
        assertNotNull(launchId)
        assertTrue(launchId!!.isNotBlank())
        assertEquals(1, intent.getIntExtra(LaunchContract.DIAGNOSTIC_ATTEMPT, 0))
        assertFalse(intent.hasExtra(LaunchContract.DIAGNOSTIC_OPERATION_ID))
        assertEquals(token, intent.getStringExtra(LaunchContract.CMVS_LAUNCH_TOKEN))
        assertEquals("session-fixture", intent.getStringExtra(LaunchContract.PLAYTIME_SESSION_ID))
        assertEquals(42L, intent.getLongExtra(LaunchContract.PLAYTIME_SESSION_STARTED_AT, 0L))
        assertEquals("data-key-fixture", intent.getStringExtra(LaunchContract.PLAYTIME_DATA_KEY))
        assertEquals("settings-key-fixture", intent.getStringExtra(LaunchContract.SETTINGS_DATA_KEY))
        assertEquals(
            1_700_000_000_000L,
            intent.getLongExtra(LaunchContract.PLAYTIME_SESSION_WALL_STARTED_AT, 0L),
        )
        val extras = requireNotNull(intent.extras)
        assertTrue(extras.get(LaunchContract.DIAGNOSTIC_ENGINE) is String)
        assertTrue(extras.get(LaunchContract.CMVS_LAUNCH_TOKEN) is String)
        assertTrue(extras.get(LaunchContract.PLAYTIME_SESSION_ID) is String)
        assertTrue(extras.get(LaunchContract.PLAYTIME_SESSION_STARTED_AT) is Long)
        assertTrue(extras.get(LaunchContract.PLAYTIME_SESSION_WALL_STARTED_AT) is Long)
    }

    /** 引擎进程被复用时对照表缓存可能是旧的，启动 Intent 里的键优先；别的游戏的 Intent 不算数。 */
    @Test
    fun engineReadsItsDataKeysFromTheLaunchIntentFirst() {
        val launch = Intent()
            .putExtra(LaunchContract.ROOT_URI, "/games/a")
            .putExtra(LaunchContract.SETTINGS_DATA_KEY, "dossier:a")
            .putExtra(LaunchContract.PLAYTIME_DATA_KEY, "/old/a")
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val host = object : Activity() {
                fun attach(base: Context) = attachBaseContext(base)
            }
            host.attach(InstrumentationRegistry.getInstrumentation().targetContext)
            host.intent = launch
            assertEquals("dossier:a", GameDataKeyAliases.settingsKey(host, "/games/a"))
            assertEquals("/old/a", GameDataKeyAliases.playtimeKey(host, "/games/a"))
            assertEquals("/games/none", GameDataKeyAliases.settingsKey(host, "/games/none"))
        }
    }

    @Test
    fun nullCmvsTokenAndNullPlaytimeLeaveTheirExtrasUnset() {
        val intent = Intent()
        attachBuiltinSharedExtras(
            intent = intent,
            game = game,
            diagnostics = null,
            cmvsToken = null,
            playtime = null,
        )
        assertEquals(game.uri, intent.getStringExtra(LaunchContract.ROOT_URI))
        assertFalse(intent.hasExtra(LaunchContract.CMVS_LAUNCH_TOKEN))
        assertFalse(intent.hasExtra(LaunchContract.PLAYTIME_SESSION_ID))
        assertFalse(intent.hasExtra(LaunchContract.PLAYTIME_SESSION_STARTED_AT))
        assertFalse(intent.hasExtra(LaunchContract.PLAYTIME_SESSION_WALL_STARTED_AT))
        assertFalse(intent.hasExtra(LaunchContract.DIAGNOSTIC_ENGINE))
        assertFalse(intent.hasExtra(LaunchContract.DIAGNOSTIC_LAUNCH_ID))
        assertFalse(intent.hasExtra(LaunchContract.DIAGNOSTIC_ATTEMPT))
        assertFalse(intent.hasExtra(LaunchContract.DIAGNOSTIC_OPERATION_ID))
    }
}
