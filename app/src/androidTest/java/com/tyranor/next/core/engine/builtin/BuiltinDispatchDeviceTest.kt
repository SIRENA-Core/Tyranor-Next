package com.tyranor.next.core.engine.builtin

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.core.diagnostics.DiagnosticEvent
import com.core.diagnostics.Diagnostics
import com.core.engine.LaunchContract
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.launch.CmvsDiagnosticFailure
import com.tyranor.next.core.game.launch.LaunchDiagnostics
import com.tyranor.next.core.game.launch.LaunchFailureBus
import com.tyranor.next.core.game.launch.LaunchResult
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.settings.EngineSettingsResolver
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises dispatchBuiltinLaunch glue without launching a real host Activity. */
@RunWith(AndroidJUnit4::class)
class BuiltinDispatchDeviceTest {
    private val app: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(app.cacheDir, "builtin-dispatch-${UUID.randomUUID()}")

    @Test
    fun requiredPackFailurePreventsBuildStartAndCompletion() = runBlocking {
        val game = fixture(EngineType.FVP)
        var builds = 0
        var starts = 0
        var completes = 0
        var ensured = 0
        val result = dispatchBuiltinLaunch(
            context = app,
            game = game,
            settings = settings(game),
            diagnostics = LaunchDiagnostics(game.engine, "LAUNCH"),
            cmvsToken = null,
            onDispatched = {},
            buildIntent = {
                builds++
                BuiltinDispatchIntent(intent = Intent())
            },
            classifyFailure = { LaunchResult.Failure.StartFailed("classified") },
            complete = {
                completes++
                LaunchResult.Success
            },
            ensurePack = { _, _ ->
                ensured++
                false
            },
            startActivity = { _, _ -> starts++ },
        )
        assertEquals(LaunchResult.Failure.EngineLibraryPackFailed("fvp"), result)
        assertEquals(1, ensured)
        assertEquals(0, builds)
        assertEquals(0, starts)
        assertEquals(0, completes)
    }

    @Test
    fun optionalPackDegradeDispatchesOnceWithAttributedDiagnosticsAndSharedExtras() = runBlocking {
        val game = fixture(EngineType.ONS)
        val diagnostics = LaunchDiagnostics(game.engine, "LAUNCH")
        val ensured = mutableListOf<String>()
        var captured: Intent? = null
        var completes = 0
        var nowCalls = 0
        var sessionIds = 0
        val result = dispatchBuiltinLaunch(
            context = app,
            game = game,
            settings = settings(game),
            diagnostics = diagnostics,
            cmvsToken = null,
            onDispatched = {},
            buildIntent = {
                BuiltinDispatchIntent(
                    intent = Intent()
                        .putExtra(LaunchContract.PATH, "  raw  ")
                        .putExtra(LaunchContract.GAME_PATH, ""),
                )
            },
            classifyFailure = { LaunchResult.Failure.StartFailed("classified") },
            complete = {
                completes++
                LaunchResult.Success
            },
            ensurePack = { _, packId ->
                ensured += packId
                false
            },
            startActivity = { _, intent -> captured = intent },
            now = {
                nowCalls++
                4242L
            },
            nextSessionOrder = { _, wallStartedAt ->
                assertEquals(4242L, wallStartedAt)
                77L
            },
            newSessionId = {
                sessionIds++
                "session-fixture"
            },
        )
        assertEquals(LaunchResult.Success, result)
        assertEquals(listOf("ijk"), ensured)
        assertEquals(1, completes)
        assertEquals(1, sessionIds)
        assertEquals(2, nowCalls)
        val intent = requireNotNull(captured)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertEquals(game.uri, intent.getStringExtra(LaunchContract.ROOT_URI))
        assertEquals("  raw  ", intent.getStringExtra(LaunchContract.PATH))
        assertEquals("", intent.getStringExtra(LaunchContract.GAME_PATH))
        assertEquals(game.engine.name, intent.getStringExtra(LaunchContract.DIAGNOSTIC_ENGINE))
        val launchId = intent.getStringExtra(LaunchContract.DIAGNOSTIC_LAUNCH_ID)
        assertNotNull(launchId)
        assertEquals(1, intent.getIntExtra(LaunchContract.DIAGNOSTIC_ATTEMPT, 0))
        assertEquals("session-fixture", intent.getStringExtra(LaunchContract.PLAYTIME_SESSION_ID))
        assertEquals(77L, intent.getLongExtra(LaunchContract.PLAYTIME_SESSION_STARTED_AT, 0L))
        assertEquals(4242L, intent.getLongExtra(LaunchContract.PLAYTIME_SESSION_WALL_STARTED_AT, 0L))
        assertFalse(intent.hasExtra(LaunchContract.CMVS_LAUNCH_TOKEN))
        assertFalse(intent.hasExtra(LaunchContract.ETHORNELL_DISPATCH_TOKEN))
        val event = awaitDiagnostic("APP_LAUNCH_VIDEO_RUNTIME_UNAVAILABLE", game.engine.name, launchId)
        assertNotNull("Optional pack degradation must record with the launch diagnostics context", event)
    }

    @Test
    fun ethornellTokenIsIssuedOnceAndAttachedBeforeStart() = runBlocking {
        val game = fixture(EngineType.ETHORNELL)
        var issued = 0
        var starts = 0
        var completes = 0
        var captured: Intent? = null
        val result = dispatchBuiltinLaunch(
            context = app,
            game = game,
            settings = settings(game),
            diagnostics = null,
            cmvsToken = null,
            onDispatched = {},
            buildIntent = { BuiltinDispatchIntent(intent = Intent()) },
            classifyFailure = { LaunchResult.Failure.StartFailed("classified") },
            complete = {
                completes++
                LaunchResult.Success
            },
            ensurePack = { _, _ -> true },
            startActivity = { _, intent ->
                starts++
                captured = intent
            },
            issueEthornellToken = { _, identity ->
                issued++
                "token-$identity"
            },
            now = { 10L },
            nextSessionOrder = { _, _ -> 20L },
            newSessionId = { "session-fixture" },
        )
        assertEquals(LaunchResult.Success, result)
        assertEquals(1, issued)
        assertEquals(1, starts)
        assertEquals(1, completes)
        val intent = requireNotNull(captured)
        assertEquals("token-${game.uri}", intent.getStringExtra(LaunchContract.ETHORNELL_DISPATCH_TOKEN))
        assertFalse(intent.hasExtra(LaunchContract.CMVS_LAUNCH_TOKEN))
    }

    @Test
    fun cmvsPostDispatchFailurePublishesAndSkipsCompletion() = runBlocking {
        val game = fixture(EngineType.CMVS)
        val diagnostics = LaunchDiagnostics(game.engine, "LAUNCH")
        val failure = LaunchResult.Failure.CmvsInitFailed("vulkan")
        LaunchFailureBus.clear()
        try {
            var starts = 0
            var completes = 0
            var delays = 0L
            var readToken: String? = null
            var readDispatchedAt = -1L
            var captured: Intent? = null
            val result = dispatchBuiltinLaunch(
                context = app,
                game = game,
                settings = settings(game),
                diagnostics = diagnostics,
                cmvsToken = "cmvs-token",
                onDispatched = {},
                buildIntent = { BuiltinDispatchIntent(intent = Intent()) },
                classifyFailure = { LaunchResult.Failure.StartFailed("classified") },
                complete = {
                    completes++
                    LaunchResult.Success
                },
                ensurePack = { _, _ -> true },
                startActivity = { _, intent ->
                    starts++
                    captured = intent
                },
                now = { 9876L },
                nextSessionOrder = { _, _ -> 5L },
                newSessionId = { "session-fixture" },
                delayForCmvs = { delayMs -> delays += delayMs },
                readCmvsFailure = { _, token, dispatchedAt ->
                    readToken = token
                    readDispatchedAt = dispatchedAt
                    CmvsDiagnosticFailure("vulkan", associated = false, reported = true)
                },
            )
            assertEquals(failure, result)
            assertEquals(1, starts)
            assertEquals(0, completes)
            assertEquals(1800L, delays)
            assertEquals("cmvs-token", readToken)
            assertEquals(9876L, readDispatchedAt)
            assertTrue(diagnostics.cmvsErrorReportedByHost)
            assertTrue(diagnostics.cmvsErrorUnassociated)
            assertEquals("cmvs-token", requireNotNull(captured).getStringExtra(LaunchContract.CMVS_LAUNCH_TOKEN))
            assertEquals(failure, LaunchFailureBus.failure.value)
        } finally {
            LaunchFailureBus.clear()
        }
    }

    @Test
    fun buildFailureIsClassifiedWithoutStartOrCompletion() = runBlocking {
        val game = fixture(EngineType.TYRANO)
        var classified = 0
        var starts = 0
        var completes = 0
        val result = dispatchBuiltinLaunch(
            context = app,
            game = game,
            settings = settings(game),
            diagnostics = null,
            cmvsToken = null,
            onDispatched = {},
            buildIntent = { throw IllegalStateException("build failed") },
            classifyFailure = { error ->
                classified++
                LaunchResult.Failure.StartFailed(error.message)
            },
            complete = {
                completes++
                LaunchResult.Success
            },
            ensurePack = { _, _ -> true },
            startActivity = { _, _ -> starts++ },
        )
        assertEquals(LaunchResult.Failure.StartFailed("build failed"), result)
        assertEquals(1, classified)
        assertEquals(0, starts)
        assertEquals(0, completes)
    }

    @Test
    fun typedBuildFailureReturnsWithoutAttachStartOrCompletion() = runBlocking {
        val game = fixture(EngineType.ARTEMIS)
        val failure = LaunchResult.Failure.ArtemisSettingsUnavailable
        var starts = 0
        var completes = 0
        var classifyCalls = 0
        val result = dispatchBuiltinLaunch(
            context = app,
            game = game,
            settings = settings(game),
            diagnostics = null,
            cmvsToken = null,
            onDispatched = {},
            buildIntent = { BuiltinDispatchIntent(failure = failure) },
            classifyFailure = {
                classifyCalls++
                LaunchResult.Failure.StartFailed(it.message)
            },
            complete = {
                completes++
                LaunchResult.Success
            },
            ensurePack = { _, _ -> true },
            startActivity = { _, _ -> starts++ },
        )
        assertEquals(failure, result)
        assertEquals(0, starts)
        assertEquals(0, completes)
        assertEquals(0, classifyCalls)
    }

    private fun fixture(engine: EngineType) = ScanGame(
        title = "Fixture",
        uri = "content://builtin-fixture/${engine.name}",
        engine = engine,
        launchTarget = "fixture",
    )

    private fun settings(game: ScanGame) = EngineSettingsResolver.resolve(app, game, root.path)

    private fun awaitDiagnostic(code: String, engine: String, launchId: String?): DiagnosticEvent? {
        val deadline = SystemClock.elapsedRealtime() + 5_000
        do {
            val snapshot = Diagnostics.snapshot(app, 200) { event ->
                event.code == code && event.context.engine == engine && event.context.launchId == launchId
            }
            if (snapshot.events.isNotEmpty()) return snapshot.events.first()
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        return null
    }
}
