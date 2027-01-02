package com.tyranor.next.core.engine.mkxp

import android.content.Context
import android.content.ContextWrapper
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * RTP 子类型目录归一与私有目录根：
 * - 子类型名（`rpgmxp` / `rpgmvx` / `rpgmvxace`）映射到 `RPGXP` / `RPGVX` / `RPGVXACE`；
 * - RTP 统一存放应用私有目录 `<externalFilesDir 或 filesDir>/mkxp_rtp/<子类型>/app`，
 *   不再读写旧 `/sdcard/JoiPlay/RTP`。
 */
class MkxpRtpDirectoryTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun mapsRtpSubtypesToDirectoryNames() {
        assertEquals("RPGXP", MkxpRuntimeEnvironment.rtpDirName("rpgmxp"))
        assertEquals("RPGVX", MkxpRuntimeEnvironment.rtpDirName("rpgmvx"))
        assertEquals("RPGVXACE", MkxpRuntimeEnvironment.rtpDirName("rpgmvxace"))
        assertEquals("mkxp-z", MkxpRuntimeEnvironment.rtpDirName("mkxp-z"))
        assertEquals("mkxp-z", MkxpRuntimeEnvironment.rtpDirName("mkxpz"))
        assertEquals("RPGXP", MkxpRuntimeEnvironment.rtpDirName(" RPGMXP "))
        // 直接传入目录名也必须命中同一目录（避免写入另一份重复 RTP）。
        assertEquals("RPGXP", MkxpRuntimeEnvironment.rtpDirName("RPGXP"))
        assertEquals("RPGVX", MkxpRuntimeEnvironment.rtpDirName("RPGVX"))
        assertEquals("RPGVXACE", MkxpRuntimeEnvironment.rtpDirName("RPGVXACE"))
        assertEquals("mkxp-z", MkxpRuntimeEnvironment.rtpDirName("mkxp-z"))
    }

    @Test
    fun launchPreparationUsesTheSameSubtypeNamesAsTheSettingsPage() {
        assertEquals("rpgmxp", MkxpLaunchPreparation.rtpType(MkxpRgssVersion.RGSS1))
        assertEquals("rpgmvx", MkxpLaunchPreparation.rtpType(MkxpRgssVersion.RGSS2))
        assertEquals("rpgmvxace", MkxpLaunchPreparation.rtpType(MkxpRgssVersion.RGSS3))
        assertEquals(
            "RPGVXACE",
            MkxpRuntimeEnvironment.rtpDirName(MkxpLaunchPreparation.rtpType(MkxpRgssVersion.RGSS3)),
        )
    }

    @Test
    fun rtpBaseDirUsesExternalFilesDirWhenAvailable() {
        val filesDir = temporaryFolder.newFolder("files")
        val externalFilesDir = temporaryFolder.newFolder("external-files")
        val context = FakeRtpContext(filesDir = filesDir, externalFilesDir = externalFilesDir)

        assertEquals(File(externalFilesDir, "mkxp_rtp"), MkxpRuntimeEnvironment.rtpBaseDir(context))
        assertEquals(File(externalFilesDir, "mkxp_rtp/RPGXP"), MkxpRuntimeEnvironment.rtpDir(context, "rpgmxp"))
        assertEquals(File(externalFilesDir, "mkxp_rtp/RPGVXACE"), MkxpRuntimeEnvironment.rtpDir(context, "rpgmvxace"))
    }

    @Test
    fun rtpBaseDirFallsBackToFilesDirWhenExternalStorageUnavailable() {
        val filesDir = temporaryFolder.newFolder("files-fallback")
        val context = FakeRtpContext(filesDir = filesDir, externalFilesDir = null)

        assertEquals(File(filesDir, "mkxp_rtp"), MkxpRuntimeEnvironment.rtpBaseDir(context))
        assertEquals(File(filesDir, "mkxp_rtp/RPGVX"), MkxpRuntimeEnvironment.rtpDir(context, "rpgmvx"))
    }

    @Test
    fun rtpAppDirLivesUnderPrivateRootAndNeverUnderJoiPlayRtp() {
        val filesDir = temporaryFolder.newFolder("files-app")
        val externalFilesDir = temporaryFolder.newFolder("external-app")
        val context = FakeRtpContext(filesDir = filesDir, externalFilesDir = externalFilesDir)

        val appDir = MkxpRuntimeEnvironment.rtpAppDir(context, "rpgmvx")

        assertEquals(File(externalFilesDir, "mkxp_rtp/RPGVX/app"), appDir)
        val path = appDir.absolutePath.replace('\\', '/')
        assertTrue("RTP must not live under JoiPlay/RTP: $path", !path.contains("JoiPlay/RTP"))
        assertTrue(path.startsWith(externalFilesDir.absolutePath.replace('\\', '/') + "/mkxp_rtp/"))
    }

    @Test
    fun launchPreparationReadsPrivateRootOnlyAndIgnoresLegacyJoiPlayRtp() {
        val externalFilesDir = temporaryFolder.newFolder("external-files-launch")
        val legacyExternal = temporaryFolder.newFolder("legacy-external")
        val legacyApp = File(legacyExternal, "JoiPlay/RTP/RPGXP/app/Graphics").apply { mkdirs() }
        assertTrue(legacyApp.isDirectory)

        // 旧 JoiPlay/RTP 下的文件不被当作新私有根里的 RTP。
        assertEquals(
            emptyList<File>(),
            MkxpLaunchPreparation.selectRtpRoots(MkxpRgssVersion.RGSS1, File(externalFilesDir, "mkxp_rtp")),
        )

        val privateApp = File(externalFilesDir, "mkxp_rtp/RPGXP/app/Graphics").apply { mkdirs() }
        assertEquals(
            listOf(File(externalFilesDir, "mkxp_rtp/RPGXP/app")),
            MkxpLaunchPreparation.selectRtpRoots(MkxpRgssVersion.RGSS1, File(externalFilesDir, "mkxp_rtp")),
        )
        assertTrue(privateApp.isDirectory)
    }

    @Test
    fun rtpStatusAndClearUsePrivateRoot() {
        val filesDir = temporaryFolder.newFolder("files-status")
        val externalFilesDir = temporaryFolder.newFolder("external-status")
        val context = FakeRtpContext(filesDir = filesDir, externalFilesDir = externalFilesDir)

        assertEquals(RtpStatus.DirectoryMissing, MkxpRuntimeEnvironment.rtpStatus(context, "rpgmxp"))
        val app = File(externalFilesDir, "mkxp_rtp/RPGXP/app/Graphics").apply { mkdirs() }
        assertTrue(app.isDirectory)
        assertEquals(RtpStatus.Imported, MkxpRuntimeEnvironment.rtpStatus(context, "rpgmxp"))
        assertTrue(MkxpRuntimeEnvironment.isRtpImported(context, "rpgmxp"))
        assertEquals(
            MkxpRuntimeEnvironment.RtpClearResult.CLEARED,
            MkxpRuntimeEnvironment.clearRtp(context, "rpgmxp"),
        )
        assertEquals(RtpStatus.NotImported, MkxpRuntimeEnvironment.rtpStatus(context, "rpgmxp"))
    }

    private class FakeRtpContext(
        private val filesDir: File,
        private val externalFilesDir: File?,
    ) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = filesDir
        override fun getExternalFilesDir(type: String?): File? = externalFilesDir
    }
}
