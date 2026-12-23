package com.tyranor.next.core.engine.builtin

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.launch.LaunchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BuiltinLaunchAttemptTest {
    @Test
    fun missingRequiredPackStopsBeforeBuildAttachStartOrCompletion() = runBlocking {
        val events = mutableListOf<String>()
        var optionalCallbacks = 0
        val result = runBuiltinLaunchAttempt(
            runtimePacks = listOf(BuiltinRuntimePack("siglus")),
            ensurePack = { packId ->
                events += "ensure:$packId"
                false
            },
            onOptionalPackUnavailable = { packId ->
                optionalCallbacks++
                events += "optional:$packId"
            },
            build = {
                events += "build"
                "intent"
            },
            attach = { events += "attach" },
            checkActive = { events += "checkActive" },
            prepareStart = { events += "prepareStart" },
            start = { events += "start" },
            afterStart = { _, _ ->
                events += "afterStart"
                null
            },
            publishFailure = { events += "publishFailure" },
            complete = {
                events += "complete"
                LaunchResult.Success
            },
            classifyFailure = {
                events += "classifyFailure"
                LaunchResult.Failure.StartFailed("classified")
            },
            now = {
                events += "now"
                1L
            },
        )
        assertEquals(LaunchResult.Failure.EngineLibraryPackFailed("siglus"), result)
        assertEquals(listOf("checkActive", "ensure:siglus"), events)
        assertEquals(0, optionalCallbacks)
    }

    @Test
    fun optionalPackFailureNotifiesOnceAndContinuesToSuccess() = runBlocking {
        val events = mutableListOf<String>()
        val optionalFailures = mutableListOf<String>()
        var completeCalls = 0
        val result = runBuiltinLaunchAttempt(
            runtimePacks = listOf(
                BuiltinRuntimePack("first"),
                BuiltinRuntimePack("ijk", optional = true),
                BuiltinRuntimePack("last"),
            ),
            ensurePack = { packId ->
                events += "ensure:$packId"
                packId != "ijk"
            },
            onOptionalPackUnavailable = { packId ->
                optionalFailures += packId
                events += "optional:$packId"
            },
            build = {
                events += "build"
                "intent"
            },
            attach = { events += "attach:$it" },
            prepareStart = { events += "prepareStart:$it" },
            start = { events += "start:$it" },
            complete = {
                completeCalls++
                events += "complete"
                LaunchResult.Success
            },
            classifyFailure = {
                events += "classifyFailure"
                LaunchResult.Failure.StartFailed("classified")
            },
        )
        assertEquals(LaunchResult.Success, result)
        assertEquals(listOf("ijk"), optionalFailures)
        assertEquals(1, completeCalls)
        assertEquals(
            listOf(
                "ensure:first",
                "ensure:ijk",
                "optional:ijk",
                "ensure:last",
                "build",
                "attach:intent",
                "prepareStart:intent",
                "start:intent",
                "complete",
            ),
            events,
        )
    }

    @Test
    fun successfulAttemptRunsOnceInOrderAndUsesNowOnlyForDispatchedAt() = runBlocking {
        val events = mutableListOf<String>()
        var nowCalls = 0
        var dispatchedAtSeen = -1L
        var completeCalls = 0
        val result = runBuiltinLaunchAttempt(
            runtimePacks = emptyList(),
            ensurePack = { events += "ensure:$it"; true },
            onOptionalPackUnavailable = { events += "optional:$it" },
            build = {
                events += "build"
                "intent"
            },
            attach = { events += "attach:$it" },
            prepareStart = { events += "prepareStart:$it" },
            start = { events += "start:$it" },
            afterStart = { intent, dispatchedAt ->
                events += "afterStart:$intent"
                dispatchedAtSeen = dispatchedAt
                null
            },
            publishFailure = { events += "publishFailure" },
            complete = {
                completeCalls++
                events += "complete"
                LaunchResult.Success
            },
            classifyFailure = {
                events += "classifyFailure"
                LaunchResult.Failure.StartFailed("classified")
            },
            now = {
                nowCalls++
                events += "now"
                1_234L
            },
        )
        assertEquals(LaunchResult.Success, result)
        assertEquals(1, completeCalls)
        assertEquals(1, nowCalls)
        assertEquals(1_234L, dispatchedAtSeen)
        assertEquals(
            listOf(
                "build",
                "attach:intent",
                "prepareStart:intent",
                "now",
                "start:intent",
                "afterStart:intent",
                "complete",
            ),
            events,
        )
    }

    @Test
    fun afterStartFailureIsPublishedOnceAndSkipsCompletion() = runBlocking {
        val failure = LaunchResult.Failure.CmvsInitFailed("vulkan")
        val published = mutableListOf<LaunchResult.Failure>()
        var startCalls = 0
        var completeCalls = 0
        val result = runBuiltinLaunchAttempt(
            runtimePacks = emptyList(),
            ensurePack = { true },
            onOptionalPackUnavailable = {},
            build = { "intent" },
            attach = {},
            prepareStart = {},
            start = { startCalls++ },
            afterStart = { _, _ -> failure },
            publishFailure = { published += it },
            complete = {
                completeCalls++
                LaunchResult.Success
            },
            classifyFailure = { LaunchResult.Failure.StartFailed("classified") },
        )
        assertSame(failure, result)
        assertEquals(listOf<LaunchResult.Failure>(failure), published)
        assertEquals(1, startCalls)
        assertEquals(0, completeCalls)
    }

    @Test
    fun cancellationBeforePackPreparationSkipsEverySubsequentStep() = runBlocking {
        val cancellation = CancellationException("cancelled after blocking preparation")
        var activeChecks = 0
        var ensureCalls = 0
        var optionalCalls = 0
        var buildCalls = 0
        var attachCalls = 0
        var prepareCalls = 0
        var startCalls = 0
        var publishCalls = 0
        var completeCalls = 0
        var classifyCalls = 0
        var nowCalls = 0
        val observed = try {
            runBuiltinLaunchAttempt(
                runtimePacks = listOf(BuiltinRuntimePack("siglus"), BuiltinRuntimePack("ijk", optional = true)),
                ensurePack = {
                    ensureCalls++
                    true
                },
                onOptionalPackUnavailable = { optionalCalls++ },
                build = {
                    buildCalls++
                    "intent"
                },
                attach = { attachCalls++ },
                checkActive = {
                    activeChecks++
                    if (activeChecks == 1) throw cancellation
                },
                prepareStart = { prepareCalls++ },
                start = { startCalls++ },
                publishFailure = { publishCalls++ },
                complete = {
                    completeCalls++
                    LaunchResult.Success
                },
                classifyFailure = {
                    classifyCalls++
                    LaunchResult.Failure.StartFailed("classified")
                },
                now = {
                    nowCalls++
                    1L
                },
            )
            throw AssertionError("Cancellation was swallowed")
        } catch (caught: CancellationException) {
            caught
        }
        assertSame(cancellation, observed)
        assertEquals(1, activeChecks)
        assertEquals(0, ensureCalls)
        assertEquals(0, optionalCalls)
        assertEquals(0, buildCalls)
        assertEquals(0, attachCalls)
        assertEquals(0, prepareCalls)
        assertEquals(0, startCalls)
        assertEquals(0, publishCalls)
        assertEquals(0, completeCalls)
        assertEquals(0, classifyCalls)
        assertEquals(0, nowCalls)
    }

    @Test
    fun cancellationAfterIntentAttachmentSkipsStartAndCompletion() = runBlocking {
        val cancellation = CancellationException("cancelled before startActivity")
        var activeChecks = 0
        var ensureCalls = 0
        var buildCalls = 0
        var attachCalls = 0
        var prepareCalls = 0
        var startCalls = 0
        var publishCalls = 0
        var completeCalls = 0
        var classifyCalls = 0
        var nowCalls = 0
        val observed = try {
            runBuiltinLaunchAttempt(
                runtimePacks = listOf(BuiltinRuntimePack("siglus")),
                ensurePack = {
                    ensureCalls++
                    true
                },
                onOptionalPackUnavailable = {},
                build = {
                    buildCalls++
                    "intent"
                },
                attach = { attachCalls++ },
                checkActive = {
                    activeChecks++
                    if (activeChecks == 2) throw cancellation
                },
                prepareStart = { prepareCalls++ },
                start = { startCalls++ },
                publishFailure = { publishCalls++ },
                complete = {
                    completeCalls++
                    LaunchResult.Success
                },
                classifyFailure = {
                    classifyCalls++
                    LaunchResult.Failure.StartFailed("classified")
                },
                now = {
                    nowCalls++
                    1L
                },
            )
            throw AssertionError("Cancellation was swallowed")
        } catch (caught: CancellationException) {
            caught
        }
        assertSame(cancellation, observed)
        assertEquals(2, activeChecks)
        assertEquals(1, ensureCalls)
        assertEquals(1, buildCalls)
        assertEquals(1, attachCalls)
        assertEquals(0, prepareCalls)
        assertEquals(0, startCalls)
        assertEquals(0, publishCalls)
        assertEquals(0, completeCalls)
        assertEquals(0, classifyCalls)
        assertEquals(0, nowCalls)
    }

    @Test
    fun startFailureIsClassifiedOnceWithoutCompletion() = runBlocking {
        val startFailure = IllegalStateException("startActivity failed")
        val classified = LaunchResult.Failure.StartFailed("startActivity failed")
        var buildCalls = 0
        var startCalls = 0
        var completeCalls = 0
        var classifyCalls = 0
        var classifiedArgument: Exception? = null
        val result = runBuiltinLaunchAttempt(
            runtimePacks = emptyList(),
            ensurePack = { true },
            onOptionalPackUnavailable = {},
            build = {
                buildCalls++
                "intent"
            },
            attach = {},
            prepareStart = {},
            start = {
                startCalls++
                throw startFailure
            },
            publishFailure = { error("publishFailure must not run") },
            complete = {
                completeCalls++
                LaunchResult.Success
            },
            classifyFailure = { error ->
                classifyCalls++
                classifiedArgument = error
                classified
            },
        )
        assertSame(classified, result)
        assertEquals(1, classifyCalls)
        assertSame(startFailure, classifiedArgument)
        assertEquals(1, buildCalls)
        assertEquals(1, startCalls)
        assertEquals(0, completeCalls)
    }

    @Test
    fun typedBuildFailureReturnsBeforeAttachStartOrCompletionWithoutClassification() = runBlocking {
        val events = mutableListOf<String>()
        val failure = LaunchResult.Failure.ArtemisSettingsUnavailable
        val result = runBuiltinLaunchAttempt(
            runtimePacks = emptyList(),
            ensurePack = { true },
            onOptionalPackUnavailable = {},
            build = {
                events += "build"
                "failed"
            },
            buildFailure = { candidate ->
                events += "buildFailure:$candidate"
                if (candidate == "failed") failure else null
            },
            attach = { events += "attach" },
            prepareStart = { events += "prepareStart" },
            start = { events += "start" },
            complete = {
                events += "complete"
                LaunchResult.Success
            },
            classifyFailure = {
                events += "classifyFailure"
                LaunchResult.Failure.StartFailed("classified")
            },
        )
        assertEquals(failure, result)
        assertEquals(listOf("build", "buildFailure:failed"), events)
    }

    @Test
    fun completionCancellationPropagatesWithoutClassification() = runBlocking {
        val cancellation = CancellationException("cancelled during completion")
        var startCalls = 0
        var completeCalls = 0
        var classifyCalls = 0
        val observed = try {
            runBuiltinLaunchAttempt(
                runtimePacks = emptyList(),
                ensurePack = { true },
                onOptionalPackUnavailable = {},
                build = { "intent" },
                attach = {},
                prepareStart = {},
                start = { startCalls++ },
                complete = {
                    completeCalls++
                    throw cancellation
                },
                classifyFailure = {
                    classifyCalls++
                    LaunchResult.Failure.StartFailed("classified")
                },
            )
            throw AssertionError("Cancellation was swallowed")
        } catch (caught: CancellationException) {
            caught
        }
        assertSame(cancellation, observed)
        assertEquals(1, startCalls)
        assertEquals(1, completeCalls)
        assertEquals(0, classifyCalls)
    }

    @Test
    fun postDispatchBookkeepingExceptionDoesNotBecomeLaunchFailureAndStillCompletes() = runBlocking {
        val afterStartError = IllegalStateException("cmvs probe failed")
        val reported = mutableListOf<Exception>()
        var completeCalls = 0
        var classifyCalls = 0
        val result = runBuiltinLaunchAttempt(
            runtimePacks = emptyList(),
            ensurePack = { true },
            onOptionalPackUnavailable = {},
            build = { "intent" },
            attach = {},
            prepareStart = {},
            start = {},
            afterStart = { _, _ -> throw afterStartError },
            publishFailure = { error("publishFailure must not run") },
            complete = {
                completeCalls++
                LaunchResult.Success
            },
            classifyFailure = {
                classifyCalls++
                LaunchResult.Failure.StartFailed("classified")
            },
            onPostDispatchError = { reported += it },
        )
        assertEquals(LaunchResult.Success, result)
        assertEquals(listOf<Exception>(afterStartError), reported)
        assertEquals(1, completeCalls)
        assertEquals(0, classifyCalls)
    }

    @Test
    fun completionExceptionAfterDispatchReturnsSuccessWithoutClassification() = runBlocking {
        val bookkeepingError = IllegalStateException("completion bookkeeping failed")
        val reported = mutableListOf<Exception>()
        var classifyCalls = 0
        val result = runBuiltinLaunchAttempt(
            runtimePacks = emptyList(),
            ensurePack = { true },
            onOptionalPackUnavailable = {},
            build = { "intent" },
            attach = {},
            prepareStart = {},
            start = {},
            complete = { throw bookkeepingError },
            classifyFailure = {
                classifyCalls++
                LaunchResult.Failure.StartFailed("classified")
            },
            onPostDispatchError = { reported += it },
        )
        assertEquals(LaunchResult.Success, result)
        assertEquals(listOf<Exception>(bookkeepingError), reported)
        assertEquals(0, classifyCalls)
    }

    @Test
    fun requiredPackFailureNotifiesOnceAndStillStops() = runBlocking {
        val notified = mutableListOf<String>()
        var buildCalls = 0
        val result = runBuiltinLaunchAttempt(
            runtimePacks = listOf(BuiltinRuntimePack("fvp")),
            ensurePack = { false },
            onOptionalPackUnavailable = {},
            build = {
                buildCalls++
                "intent"
            },
            attach = {},
            prepareStart = {},
            start = {},
            complete = { LaunchResult.Success },
            classifyFailure = { LaunchResult.Failure.StartFailed("classified") },
            onRequiredPackUnavailable = { notified += it },
        )
        assertEquals(LaunchResult.Failure.EngineLibraryPackFailed("fvp"), result)
        assertEquals(listOf("fvp"), notified)
        assertEquals(0, buildCalls)
    }

    @Test
    fun packPreparationExceptionPropagatesWithoutClassification() = runBlocking {
        val failure = IllegalStateException("ensure failed")
        var classifyCalls = 0
        var startCalls = 0
        val observed = try {
            runBuiltinLaunchAttempt(
                runtimePacks = listOf(BuiltinRuntimePack("fvp")),
                ensurePack = { throw failure },
                onOptionalPackUnavailable = {},
                build = { "intent" },
                attach = {},
                prepareStart = {},
                start = { startCalls++ },
                complete = { LaunchResult.Success },
                classifyFailure = {
                    classifyCalls++
                    LaunchResult.Failure.StartFailed("classified")
                },
            )
            throw AssertionError("Pack preparation exception was swallowed")
        } catch (caught: IllegalStateException) {
            caught
        }
        assertSame(failure, observed)
        assertEquals(0, classifyCalls)
        assertEquals(0, startCalls)
    }

    @Test
    fun playtimeSessionSkipsInjectedCallsForUnsupportedEngineOrBlankUri() {
        val calls = mutableListOf<String>()
        val now: () -> Long = {
            calls += "now"
            error("unexpected now")
        }
        val nextOrder: (Long) -> Long = {
            calls += "nextOrder"
            error("unexpected nextOrder")
        }
        val newSessionId: () -> String = {
            calls += "newSessionId"
            error("unexpected newSessionId")
        }
        for (engine in listOf(EngineType.UNKNOWN, EngineType.RENPY, EngineType.ANDROID_APP, EngineType.PSP)) {
            assertNull(builtinPlaytimeSession(engine, "content://fixture/game", now, nextOrder, newSessionId))
        }
        for (uri in listOf("", " ", "\t\n")) {
            assertNull(builtinPlaytimeSession(EngineType.KIRIKIRI, uri, now, nextOrder, newSessionId))
        }
        assertTrue(calls.isEmpty())
    }

    @Test
    fun playtimeSessionGeneratesNowOrderAndIdOnceInOrder() {
        val events = mutableListOf<String>()
        val session = builtinPlaytimeSession(
            engine = EngineType.KIRIKIRI,
            gameUri = "content://fixture/game",
            now = {
                events += "now"
                111L
            },
            nextOrder = { wallStartedAt ->
                events += "nextOrder:$wallStartedAt"
                222L
            },
            newSessionId = {
                events += "newSessionId"
                "session-fixture"
            },
        )
        assertEquals(BuiltinPlaytimeSession("session-fixture", 222L, 111L, "content://fixture/game"), session)
        assertEquals(listOf("now", "nextOrder:111", "newSessionId"), events)
    }
}
