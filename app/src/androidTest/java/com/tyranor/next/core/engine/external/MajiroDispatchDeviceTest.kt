package com.tyranor.next.core.engine.external

import android.content.ContextWrapper
import android.content.Intent
import android.os.Environment
import androidx.documentfile.provider.DocumentFile
import androidx.test.platform.app.InstrumentationRegistry
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.GamePathUtils
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.save.SaveImportTransaction
import com.tyranor.next.core.game.save.sync.SaveSyncException
import com.tyranor.next.core.game.save.sync.SaveSyncRuntime
import com.tyranor.next.core.game.scan.EngineScanner
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MajiroDispatchDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @get:Rule
    val temp = TemporaryFolder(context.cacheDir)

    @Test
    fun failedDurableWriteRejectsMajiroButNotOptionalHosts() {
        val broken = object : ContextWrapper(context) {
            override fun getNoBackupFilesDir(): File = throw java.io.IOException("fixture")
        }
        val game = ScanGame("Game", temp.newFolder().path, EngineType.MAJIRO, EngineScanner.LAUNCH_TARGET_GAME_DIR)
        val failure = runCatching { SaveSyncRuntime.prepareOptionalLaunchGrace(broken, game) }.exceptionOrNull()
        org.junit.Assert.assertTrue(failure is SaveSyncException)
        val age = game.copy(engine = EngineType.AGE)
        val token = SaveSyncRuntime.prepareOptionalLaunchGrace(broken, age)
        SaveSyncRuntime.finishOptionalLaunchGrace(broken, age, token, false)
    }

    @Test
    fun launchAdmissionRestoresPhysicalBackupFromAnotherUri() = runBlocking {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager())
        val root = File(Environment.getExternalStorageDirectory(), "tyn-test-" + java.util.UUID.randomUUID())
        check(root.mkdir())
        try {
            val game = ScanGame("Game", root.path, EngineType.MAJIRO, EngineScanner.LAUNCH_TARGET_GAME_DIR)
            val destination = root.resolve("SaveData")
            val backup = root.resolve("SaveData.import_backup").apply { mkdir() }
            backup.resolve("slot.sav").writeText("progress")
            SaveImportTransaction(destination, "previous-uri").prepare(root.resolve("stage").apply { mkdir() })
            val ticket = SaveSyncRuntime.prepareLaunch(context, game)
            try {
                assertEquals("progress", destination.resolve("slot.sav").readText())
            } finally {
                SaveSyncRuntime.finishLaunch(context, game, ticket, false)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun minoriKeepsUriGrantsAndGraphicsDefaults() {
        val root = temp.newFolder()
        val game = ScanGame("Game", root.path, EngineType.MINORI, EngineScanner.LAUNCH_TARGET_GAME_DIR)
        val intent = ExternalEngineLauncher.dispatchIntent(
            context, MinoriExternalEngineModule, ExternalEngineLaunchRequest(game, root.path),
        )
        assertEquals(0x10000003, intent.flags)
        val keys = intent.extras!!.keySet()
        assertEquals(5, keys.count { it.startsWith("graphicsFilter") })
    }

    @Test
    fun finalIntentContainsOnlyStandardExtrasAndNoUriGrants() {
        val root = temp.newFolder()
        val game = ScanGame("Game", root.path, EngineType.MAJIRO, EngineScanner.LAUNCH_TARGET_GAME_DIR)
        val intent = ExternalEngineLauncher.dispatchIntent(
            context, MajiroExternalEngineModule, ExternalEngineLaunchRequest(game, root.path),
        )
        val keys = setOf("PROTOCOL_VERSION", "ENGINE", "GAME_ID", "GAME_NAME", "GAME_DIR", "SETTINGS_JSON", "LOCALE")
        assertEquals(keys.map { "com.tyranor.next.extra.$it" }.toSet(), intent.extras?.keySet())
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, intent.flags)
        assertEquals("com.tyranor.next.majiro.MajiroLaunchActivity", intent.component?.className)
    }

    @Test
    fun rejectsProviderPathsAndDocumentsOutsideTheSelectedTree() {
        val provider = "content://com.android.externalstorage.documents"
        val paths = listOf(
            "content://other.documents/tree/primary%3ADownload",
            "$provider/tree/primary%3ADownload2/document/primary%3ADownload",
            "$provider/document/primary%3ADownload",
            context.cacheDir.path,
        )
        for (path in paths) {
            org.junit.Assert.assertNull(path, GamePathUtils.resolveMajiroDirectory(context, path))
        }
    }

    @Test
    fun documentFileScanPreservesFullBgiIndexAndRecognizesMajiro() {
        val root = temp.newFolder()
        val arc = root.resolve("system.arc")
        arc.writeBytes(ByteArray(52).apply {
            "PackFile    ".toByteArray().copyInto(this)
            this[12] = 1
            "ipl._bp".toByteArray().copyInto(this, 16)
            this[36] = 4
        })
        fun detect() = EngineScanner.detectEngine(context, DocumentFile.fromFile(root)).engine
        assertEquals(EngineType.ETHORNELL, detect())
        arc.writeText("MajiroArcV3.000")
        assertEquals(EngineType.MAJIRO, detect())
    }
}
