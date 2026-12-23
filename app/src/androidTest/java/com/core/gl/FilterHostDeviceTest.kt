package com.core.gl

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.core.engine.LaunchContract
import com.core.ethornell.EthornellDispatchRegistry
import com.core.nativeplugin.NativeRuntimePack
import com.tyranor.next.core.engine.builtin.ethornellAdapter
import com.tyranor.next.core.engine.builtin.fvpAdapter
import com.tyranor.next.core.engine.builtin.senaAdapter
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.settings.EngineSettingsResolver
import com.tyranor.next.core.settings.GraphicsNode
import com.tyranor.next.core.settings.GraphicsOverride
import com.tyranor.next.core.settings.PerGameSettingsStore
import com.tyranor.next.core.settings.graphicsFamily
import org.junit.Assert.assertEquals
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Launch-only probe. Inspect the actual presentation separately in the remote engine process. */
class FilterHostDeviceTest {
    @Test
    fun launchIsolatedCopy() {
        val args = InstrumentationRegistry.getArguments()
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(app.packageName == "com.tyranor.next.filterreview" && args.getString("filter_test") == "true")
        val host = requireNotNull(args.getString("host"))
        val root = File(requireNotNull(args.getString("sample_copy"))).canonicalFile
        require(root.isDirectory && root.canWrite())
        val path = root.path
        val identity = Uri.fromFile(root).toString()
        val adapter = when (host) {
            "sena" -> senaAdapter
            "bgi" -> ethornellAdapter
            "fvp" -> fvpAdapter
            else -> error("Unknown host")
        }
        val id = requireNotNull(args.getString("filter_id")) { "Specify direct or a registered preset" }
        val enabled = id != "direct"
        val family = requireNotNull(adapter.engine.graphicsFamily())
        val game = ScanGame("Filter test", identity, adapter.engine, path)
        assertTrue(NativeRuntimePack.ensure(app, requireNotNull(adapter.resolve().pack)))
        val previous = PerGameSettingsStore.getGraphicsOverride(app, identity, family)
        val intent = try {
            val config = GraphicsOverride(
                enabled = enabled,
                chain = if (enabled) listOf(GraphicsNode(id)) else emptyList(),
                analyzer = true,
                refreshIntervalMs = 1000,
            )
            PerGameSettingsStore.setGraphicsOverride(app, identity, family, config)
            adapter.buildIntent(app, path, game, EngineSettingsResolver.resolve(app, game, path))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } finally {
            PerGameSettingsStore.setGraphicsOverride(app, identity, family, previous)
        }
        assertEquals(enabled, intent.getBooleanExtra(LaunchContract.GRAPHICS_FILTER_ENABLED, !enabled))
        assertEquals(enabled, intent.getBooleanExtra(LaunchContract.GRAPHICS_FILTER_ANALYZER, !enabled))
        assertEquals(1000, intent.getIntExtra(LaunchContract.GRAPHICS_FILTER_REFRESH_INTERVAL_MS, -1))
        assertTrue(intent.hasExtra(LaunchContract.GRAPHICS_FILTER_ANALYZER_POSITION))
        val chain = requireNotNull(GraphicsFilterChain.parse(intent.getStringExtra(LaunchContract.GRAPHICS_FILTER_CHAIN)))
        assertEquals(if (enabled) listOf(id) else emptyList(), chain.steps().map { it.id })
        val token = if (host == "bgi") EthornellDispatchRegistry.issue(app.filesDir, identity) else null
        if (token != null) intent.putExtra(LaunchContract.ETHORNELL_DISPATCH_TOKEN, token)
        try {
            app.startActivity(intent)
            val tasks = app.getSystemService(android.app.ActivityManager::class.java)
            fun running() = tasks.appTasks.any { it.taskInfo?.topActivity == intent.component }
            val deadline = SystemClock.uptimeMillis() + 10000
            while (!running() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(100)
            assertTrue("Host task did not start", running())
            SystemClock.sleep(if (args.getString("rebuild") == "true") 30000 else 15000)
            assertTrue("Host task exited", running())
            if (token != null) {
                assertEquals(EthornellDispatchRegistry.Stage.CLAIMED,
                    EthornellDispatchRegistry.status(app.filesDir, token)?.stage)
            }
        } finally {
            if (token != null) EthornellDispatchRegistry.revokeUnclaimed(app.filesDir, token, identity)
        }
    }
}
