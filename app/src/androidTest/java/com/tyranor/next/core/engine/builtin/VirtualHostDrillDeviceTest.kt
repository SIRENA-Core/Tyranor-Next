package com.tyranor.next.core.engine.builtin

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.core.engine.LaunchContract
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.launch.EngineLauncher
import com.tyranor.next.core.game.launch.LaunchResult
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.settings.EngineSettingsResolver
import com.tyranor.next.core.settings.ResolvedEngineSettings
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Test-only virtual host used to exercise registration, selection, dependency, Intent and error paths. */
private class VirtualHostActivity : Activity()

private class VirtualHostV2Activity : Activity()

/** Test-only typed contract; never referenced by production sources. */
private object VirtualHostContract {
    const val TOKEN = "virtual_launch_token"

    fun write(intent: Intent, path: String, rootUri: String): Intent = intent.apply {
        putExtra(LaunchContract.PATH, path)
        putExtra(LaunchContract.GAME_PATH, path)
        putExtra(LaunchContract.ROOT_URI, rootUri)
    }

    fun read(intent: Intent): Triple<String?, String?, String?> = Triple(
        intent.getStringExtra(TOKEN),
        intent.getStringExtra(LaunchContract.PATH),
        intent.getStringExtra(LaunchContract.ROOT_URI),
    )
}

private class VirtualHostAdapter : BuiltinEngineAdapter(
    EngineType.UNKNOWN,
    BuiltinLaunchPlan(VirtualHostActivity::class.java, discriminator = "Virtual"),
    mapOf("v2" to BuiltinLaunchPlan(VirtualHostV2Activity::class.java, discriminator = "VirtualV2")),
) {
    var buildCalls = 0

    override fun buildIntent(
        context: Context,
        path: String,
        game: ScanGame,
        settings: ResolvedEngineSettings,
    ): Intent {
        buildCalls++
        val plan = resolve(settings.rpgMvVersion.takeIf { it == "v2" })
        return VirtualHostContract.write(Intent(context, plan.activity), path, game.uri)
    }

    override suspend fun buildDispatchIntent(
        context: Context,
        game: ScanGame,
        path: String,
        settings: ResolvedEngineSettings,
        patchChoice: EngineLauncher.ArtemisPatchChoice?,
        prepared: BuiltinPrepareResult,
    ): BuiltinDispatchIntent {
        if (game.title == "reject") {
            return BuiltinDispatchIntent(failure = LaunchResult.Failure.GameDirUnresolved)
        }
        return BuiltinDispatchIntent(intent = buildIntent(context, path, game, settings))
    }
}

@RunWith(AndroidJUnit4::class)
class VirtualHostDrillDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val targetApp: Context = instrumentation.targetContext
    private val fixtureContext: Context = instrumentation.context
    private val root = File(targetApp.cacheDir, "virtual-host-${UUID.randomUUID()}").apply {
        check(mkdirs() || isDirectory) { "fixture directory was not created" }
    }

    @After
    fun cleanUp() {
        root.deleteRecursively()
        assertFalse("fixture directory must be removed", root.exists())
    }

    @Test
    fun registrationAndTargetSelectionAreUniqueAndDeterministic() {
        val adapter = VirtualHostAdapter()
        val registry = BuiltinEngineRegistry.index(listOf(adapter))
        assertSame(adapter, registry.getValue(EngineType.UNKNOWN))
        assertThrows(IllegalStateException::class.java) {
            BuiltinEngineRegistry.index(listOf(adapter, VirtualHostAdapter()))
        }

        assertEquals(VirtualHostActivity::class.java, adapter.resolve(null).activity)
        assertEquals(VirtualHostActivity::class.java, adapter.resolve("v0").activity)
        assertEquals(VirtualHostV2Activity::class.java, adapter.resolve("v2").activity)
        assertEquals("VirtualV2", adapter.resolve("v2").discriminator)
        assertTrue(adapter.plans.all { it.pack == null })
    }

    @Test
    fun dependencyPreparationSharedExtrasAndIntentRoundTripSucceedOnce() = runBlocking {
        val adapter = VirtualHostAdapter()
        val game = game("Virtual", "v2")
        val resolvedSettings = settings(game).copy(rpgMvVersion = "v2")
        val ensured = mutableListOf<String>()
        var optionalDegraded = 0
        var attachCalls = 0
        var completed = 0
        val started = mutableListOf<Intent>()
        val result = runBuiltinLaunchAttempt<BuiltinDispatchIntent>(
            runtimePacks = listOf(
                BuiltinRuntimePack("virtual-required"),
                BuiltinRuntimePack("virtual-video", optional = true),
            ),
            ensurePack = { pack ->
                ensured += pack
                pack == "virtual-required"
            },
            onOptionalPackUnavailable = { optionalDegraded++ },
            build = {
                adapter.buildDispatchIntent(
                    fixtureContext, game, root.path, resolvedSettings, patchChoice = null,
                    prepared = BuiltinPrepareResult(),
                )
            },
            buildFailure = { it.failure },
            attach = { dispatched ->
                attachCalls++
                val intent = requireNotNull(dispatched.intent)
                intent.putExtra(VirtualHostContract.TOKEN, "attached-token")
                attachBuiltinSharedExtras(
                    intent = intent,
                    game = game,
                    diagnostics = null,
                    cmvsToken = "virtual-cmvs-token",
                    playtime = BuiltinPlaytimeSession(
                        sessionId = "virtual-session",
                        sessionOrder = 42L,
                        wallStartedAt = 1_700_000_000_000L,
                        dataKey = "data-key-fixture",
                    ),
                )
            },
            prepareStart = { dispatched ->
                requireNotNull(dispatched.intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            start = { dispatched -> started += requireNotNull(dispatched.intent) },
            complete = {
                completed++
                LaunchResult.Success
            },
            classifyFailure = { LaunchResult.Failure.StartFailed(it.message) },
        )
        assertEquals(LaunchResult.Success, result)
        assertEquals(listOf("virtual-required", "virtual-video"), ensured)
        assertEquals(1, optionalDegraded)
        assertEquals(1, adapter.buildCalls)
        assertEquals(1, attachCalls)
        assertEquals(1, completed)
        val intent = started.single()
        assertEquals(VirtualHostV2Activity::class.java.name, intent.component?.className)
        assertEquals(fixtureContext.packageName, intent.component?.packageName)
        assertNotEquals(targetApp.packageName, intent.component?.packageName)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertEquals(Triple("attached-token", root.path, game.uri), VirtualHostContract.read(intent))
        assertEquals("virtual-cmvs-token", intent.getStringExtra(LaunchContract.CMVS_LAUNCH_TOKEN))
        assertEquals("virtual-session", intent.getStringExtra(LaunchContract.PLAYTIME_SESSION_ID))
        assertEquals(42L, intent.getLongExtra(LaunchContract.PLAYTIME_SESSION_STARTED_AT, 0L))
        assertEquals(
            1_700_000_000_000L,
            intent.getLongExtra(LaunchContract.PLAYTIME_SESSION_WALL_STARTED_AT, 0L),
        )
    }

    @Test
    fun missingRequiredPackAndTypedFailureNeverStartClassifyOrComplete() = runBlocking {
        val adapter = VirtualHostAdapter()
        val game = game("Virtual", "v2")
        val resolvedSettings = settings(game).copy(rpgMvVersion = "v2")
        var starts = 0
        var completes = 0
        var classifies = 0
        val missingPack = runBuiltinLaunchAttempt<BuiltinDispatchIntent>(
            runtimePacks = listOf(BuiltinRuntimePack("virtual-required")),
            ensurePack = { false },
            onOptionalPackUnavailable = {},
            build = {
                BuiltinDispatchIntent(intent = adapter.buildIntent(fixtureContext, root.path, game, resolvedSettings))
            },
            buildFailure = { it.failure },
            attach = {},
            prepareStart = {},
            start = { starts++ },
            complete = {
                completes++
                LaunchResult.Success
            },
            classifyFailure = {
                classifies++
                LaunchResult.Failure.StartFailed(it.message)
            },
        )
        assertEquals(LaunchResult.Failure.EngineLibraryPackFailed("virtual-required"), missingPack)
        assertEquals(0, starts)
        assertEquals(0, completes)
        assertEquals(0, classifies)
        assertEquals(0, adapter.buildCalls)

        val rejectedGame = game("reject", "v2")
        val rejected = runBuiltinLaunchAttempt<BuiltinDispatchIntent>(
            runtimePacks = emptyList(),
            ensurePack = { true },
            onOptionalPackUnavailable = {},
            build = {
                adapter.buildDispatchIntent(
                    fixtureContext, rejectedGame, root.path,
                    settings(rejectedGame).copy(rpgMvVersion = "v2"),
                    patchChoice = null, prepared = BuiltinPrepareResult(),
                )
            },
            buildFailure = { it.failure },
            attach = {},
            prepareStart = {},
            start = { starts++ },
            complete = {
                completes++
                LaunchResult.Success
            },
            classifyFailure = {
                classifies++
                LaunchResult.Failure.StartFailed(it.message)
            },
        )
        assertEquals(LaunchResult.Failure.GameDirUnresolved, rejected)
        assertEquals(0, starts)
        assertEquals(0, completes)
        assertEquals(0, classifies)
        assertEquals(0, adapter.buildCalls)
    }

    @Test
    fun buildExceptionIsClassifiedWithoutAttachStartOrCompletion() = runBlocking {
        var attachCalls = 0
        var starts = 0
        var completes = 0
        var classifies = 0
        val result = runBuiltinLaunchAttempt<BuiltinDispatchIntent>(
            runtimePacks = emptyList(),
            ensurePack = { true },
            onOptionalPackUnavailable = {},
            build = { error("virtual build failed") },
            buildFailure = { it.failure },
            attach = { attachCalls++ },
            prepareStart = {},
            start = { starts++ },
            complete = {
                completes++
                LaunchResult.Success
            },
            classifyFailure = {
                classifies++
                LaunchResult.Failure.StartFailed("classified:${it.message}")
            },
        )
        assertEquals(LaunchResult.Failure.StartFailed("classified:virtual build failed"), result)
        assertEquals(1, classifies)
        assertEquals(0, attachCalls)
        assertEquals(0, starts)
        assertEquals(0, completes)
    }

    @Test
    fun dispatchExceptionIsClassifiedWithoutCompletion() = runBlocking {
        val adapter = VirtualHostAdapter()
        val game = game("Virtual", "v2")
        val resolvedSettings = settings(game).copy(rpgMvVersion = "v2")
        var classifies = 0
        var completes = 0
        val result = runBuiltinLaunchAttempt<BuiltinDispatchIntent>(
            runtimePacks = emptyList(),
            ensurePack = { true },
            onOptionalPackUnavailable = {},
            build = {
                BuiltinDispatchIntent(intent = adapter.buildIntent(fixtureContext, root.path, game, resolvedSettings))
            },
            buildFailure = { it.failure },
            attach = {},
            prepareStart = {},
            start = { error("virtual start failed") },
            complete = {
                completes++
                LaunchResult.Success
            },
            classifyFailure = {
                classifies++
                LaunchResult.Failure.StartFailed("classified:${it.message}")
            },
        )
        assertEquals(LaunchResult.Failure.StartFailed("classified:virtual start failed"), result)
        assertEquals(1, adapter.buildCalls)
        assertEquals(1, classifies)
        assertEquals(0, completes)
    }

    private fun game(title: String, version: String) = ScanGame(
        title = title,
        uri = "content://virtual-host/${title.lowercase()}/${UUID.randomUUID()}/$version",
        engine = EngineType.FVP,
        launchTarget = "virtual",
    )

    private fun settings(game: ScanGame) = EngineSettingsResolver.resolve(targetApp, game, root.path)
}
