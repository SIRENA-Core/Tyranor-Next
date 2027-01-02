package com.tyranor.next.core.engine.mkxp

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MkxpRuntimeEnvironmentStatusTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun classifiesMissingDirectoryDistinctlyFromNotImported() {
        val root = File(temporaryFolder.root, "RPGXP")

        assertEquals(
            RtpStatus.DirectoryMissing,
            MkxpRuntimeEnvironment.classifyRtpStatus(root),
        )
    }

    @Test
    fun classifiesUnreadableDirectory() {
        val root = temporaryFolder.newFolder("RPGVX")

        assertEquals(
            RtpStatus.Unreadable,
            MkxpRuntimeEnvironment.classifyRtpStatus(
                root,
                readable = { false },
                list = { null },
            ),
        )
        assertEquals(
            RtpStatus.Unreadable,
            MkxpRuntimeEnvironment.classifyRtpStatus(
                root,
                readable = { true },
                list = { null },
            ),
        )
    }

    @Test
    fun classifiesNotImportedAndImported() {
        val root = temporaryFolder.newFolder("RPGVXACE")
        assertEquals(RtpStatus.NotImported, MkxpRuntimeEnvironment.classifyRtpStatus(root))
        val app = File(root, "app").apply { mkdirs() }
        assertEquals(RtpStatus.NotImported, MkxpRuntimeEnvironment.classifyRtpStatus(root))
        File(app, "Graphics").mkdirs()
        assertEquals(RtpStatus.Imported, MkxpRuntimeEnvironment.classifyRtpStatus(root))
        assertEquals(RtpStatus.Imported, MkxpRuntimeEnvironment.classifyRtpStatus(root))
    }

    @Test
    fun classifiesRecoveryPendingWhenPartialCannotBeRemoved() {
        val root = temporaryFolder.newFolder("pending")
        File(root, "app").mkdirs()
        File(root, "app/half.bin").writeText("half")
        File(root, ".import_backup").mkdirs()
        File(root, ".import_backup/full.bin").writeText("full")
        File(root, ".importing").writeText("")

        assertEquals(
            RtpStatus.RecoveryPending,
            MkxpRuntimeEnvironment.classifyRtpStatus(root, delete = { false }),
        )
        assertEquals(
            RtpStatus.Imported,
            MkxpRuntimeEnvironment.classifyRtpStatus(root),
        )
        assertEquals("full", File(root, "app/full.bin").readText())
    }

    @Test
    fun launchSelectsOnlyMatchingRgssRtpFromPrivateRoot() {
        val privateRoot = temporaryFolder.newFolder("private-rtp")
        val xp = File(privateRoot, "RPGXP/app/Graphics").apply { mkdirs() }
        val vx = File(privateRoot, "RPGVX/app").apply { mkdirs() }
        File(vx, "Graphics").mkdirs()
        assertTrue(xp.isDirectory)

        assertEquals(
            listOf(File(privateRoot, "RPGXP/app")),
            MkxpLaunchPreparation.selectRtpRoots(MkxpRgssVersion.RGSS1, privateRoot),
        )
        assertEquals(
            listOf(File(privateRoot, "RPGVX/app")),
            MkxpLaunchPreparation.selectRtpRoots(MkxpRgssVersion.RGSS2, privateRoot),
        )
        assertEquals(
            emptyList<File>(),
            MkxpLaunchPreparation.selectRtpRoots(MkxpRgssVersion.RGSS3, privateRoot),
        )
    }

    @Test
    fun missingRtpDoesNotFailLaunchSelection() {
        val privateRoot = temporaryFolder.newFolder("private-rtp-missing")
        assertEquals(
            emptyList<File>(),
            MkxpLaunchPreparation.selectRtpRoots(MkxpRgssVersion.RGSS1, privateRoot),
        )
        assertEquals(
            RtpStatus.DirectoryMissing,
            MkxpLaunchPreparation.rtpStatusFor(MkxpRgssVersion.RGSS1, privateRoot),
        )
    }

    @Test
    fun launchStatusReportsMissingRtpForUnimportedVersion() {
        val privateRoot = temporaryFolder.newFolder("private-status")
        assertEquals(
            RtpStatus.DirectoryMissing,
            MkxpLaunchPreparation.rtpStatusFor(MkxpRgssVersion.RGSS3, privateRoot),
        )
        val app = File(privateRoot, "RPGVXACE/app").apply { mkdirs() }
        assertEquals(
            RtpStatus.NotImported,
            MkxpLaunchPreparation.rtpStatusFor(MkxpRgssVersion.RGSS3, privateRoot),
        )
        File(app, "Graphics").mkdirs()
        assertEquals(
            RtpStatus.Imported,
            MkxpLaunchPreparation.rtpStatusFor(MkxpRgssVersion.RGSS3, privateRoot),
        )
    }

    @Test
    fun fontSourceDistinguishesUserImportAndBundledFont() {
        assertTrue(
            MkxpRuntimeEnvironment.fontSource("/sdcard/JoiPlay/fonts/demo.ttf") is MkxpFontSource.UserImport,
        )
        assertTrue(
            MkxpRuntimeEnvironment.fontSource("/storage/emulated/0/JoiPlay/fonts/demo.ttf") is MkxpFontSource.UserImport,
        )
        assertEquals(
            MkxpFontSource.BundledOpenSource,
            MkxpRuntimeEnvironment.fontSource(""),
        )
        assertEquals("user_import", MkxpRuntimeEnvironment.fontSourceLabelKey(MkxpFontSource.UserImport(true)))
        assertEquals(
            "bundled_open_source",
            MkxpRuntimeEnvironment.fontSourceLabelKey(MkxpFontSource.BundledOpenSource),
        )
        // A font outside the legacy shared folder is still a user import, but is not
        // labelled as the legacy JoiPlay/fonts path.
        val other = MkxpRuntimeEnvironment.fontSource("/data/user/0/app/files/custom/myfont.ttf")
        assertEquals(MkxpFontSource.UserImport(legacyPath = false), other)
        assertEquals("user_import", MkxpRuntimeEnvironment.fontSourceLabelKey(other))
    }

    @Test
    fun launchPreparesManagedFontCopyWithoutDeletingLegacyFile() {
        val filesDir = temporaryFolder.newFolder("files")
        val external = temporaryFolder.newFolder("external-font")
        val legacyDir = File(external, "JoiPlay/fonts").apply { mkdirs() }
        val legacyFont = File(legacyDir, "demo.ttf").apply { writeBytes(ByteArray(64) { 1 }) }

        val roots = MkxpLaunchPreparation.prepareFontRoots(
            filesDir = filesDir,
            customFontSetting = "demo.ttf",
            extraFontRoots = emptyList(),
            externalRoot = external,
        )

        assertEquals(listOf(File(filesDir, "mkxp_fonts")), roots)
        assertTrue(File(filesDir, "mkxp_fonts/Fonts/demo.ttf").isFile)
        assertTrue("legacy font must not be deleted", legacyFont.isFile)
    }

    @Test
    fun switchingFontRemovesOldManagedFontAndSameLengthDifferentBytesAreReplaced() {
        val filesDir = temporaryFolder.newFolder("files-switch")
        val external = temporaryFolder.newFolder("external-switch")
        val legacyDir = File(external, "JoiPlay/fonts").apply { mkdirs() }
        File(legacyDir, "first.ttf").writeBytes(ByteArray(64) { 1 })
        File(legacyDir, "second.ttf").writeBytes(ByteArray(64) { 2 })

        val roots1 = MkxpLaunchPreparation.prepareFontRoots(filesDir, "first.ttf", emptyList(), external)
        assertEquals(listOf(File(filesDir, "mkxp_fonts")), roots1)
        assertTrue(File(filesDir, "mkxp_fonts/Fonts/first.ttf").isFile)

        val roots2 = MkxpLaunchPreparation.prepareFontRoots(filesDir, "second.ttf", emptyList(), external)
        assertEquals(listOf(File(filesDir, "mkxp_fonts")), roots2)
        assertTrue(File(filesDir, "mkxp_fonts/Fonts/second.ttf").isFile)
        assertFalse("previous managed font must be removed", File(filesDir, "mkxp_fonts/Fonts/first.ttf").exists())
        assertTrue("legacy fonts must not be deleted", File(legacyDir, "first.ttf").isFile)

        // same length, different bytes -> must be re-copied
        File(legacyDir, "second.ttf").writeBytes(ByteArray(64) { 9 })
        MkxpLaunchPreparation.prepareFontRoots(filesDir, "second.ttf", emptyList(), external)
        assertEquals(9.toByte(), File(filesDir, "mkxp_fonts/Fonts/second.ttf").readBytes()[0])

        // no font selected -> managed folder no longer mounted
        val none = MkxpLaunchPreparation.prepareFontRoots(filesDir, "", emptyList(), external)
        assertTrue(none.isEmpty())
        assertFalse(File(filesDir, "mkxp_fonts/Fonts/second.ttf").exists())

        // Selected source becomes empty/unreadable -> stale private copy must not be mounted
        File(legacyDir, "third.ttf").writeBytes(ByteArray(32) { 3 })
        val third = MkxpLaunchPreparation.prepareFontRoots(filesDir, "third.ttf", emptyList(), external)
        assertEquals(listOf(File(filesDir, "mkxp_fonts")), third)
        File(legacyDir, "third.ttf").writeBytes(ByteArray(0))
        val emptySource = MkxpLaunchPreparation.prepareFontRoots(filesDir, "third.ttf", emptyList(), external)
        assertTrue(emptySource.isEmpty())
        assertFalse(File(filesDir, "mkxp_fonts/Fonts/third.ttf").exists())
    }

    @Test
    fun overlayGameKeyNormalizesLocalPathsAndKeepsUnresolvableUri() {
        val dir = temporaryFolder.newFolder("game-key")
        val canonical = dir.canonicalPath
        // Plain path URIs and empty/blank URIs canonicalize to the resolved directory path.
        assertEquals(canonical, MkxpLaunchPreparation.overlayGameKey(dir.absolutePath, "/other"))
        assertEquals(canonical, MkxpLaunchPreparation.overlayGameKey("file://" + dir.absolutePath.replace('\\', '/'), "/other"))
        assertEquals(canonical, MkxpLaunchPreparation.overlayGameKey(null, dir.absolutePath))
        assertEquals(canonical, MkxpLaunchPreparation.overlayGameKey("  ", dir.absolutePath))
        // Unresolvable content URI (e.g. unmocked android.net.Uri in JVM) keeps the trimmed URI.
        assertEquals("content://games/a", MkxpLaunchPreparation.overlayGameKey(" content://games/a ", dir.absolutePath))
        // UI helper and launch helper resolve to the same upper root for the same record.
        val files = temporaryFolder.newFolder("files-key")
        assertEquals(
            MkxpLaunchPreparation.overlayUpperRootForGame(files, dir.absolutePath, dir.absolutePath),
            MkxpLaunchPreparation.overlayUpperRootFor(files, MkxpLaunchPreparation.overlayGameKey(dir.absolutePath, dir.absolutePath)),
        )
    }

    @Test
    fun overlayUpperRootIsStableAndOutsideRuntimeCache() {
        val files = temporaryFolder.newFolder("files2")
        val first = MkxpLaunchPreparation.overlayUpperRootFor(files, "content://games/a")
        val second = MkxpLaunchPreparation.overlayUpperRootFor(files, "content://games/a")
        assertEquals(first, second)
        assertEquals(
            File(File(File(files, "mkxp_overlay"), MkxpLaunchPreparation.sha256Hex("content://games/a")), "upper"),
            first,
        )
    }

    @Test
    fun launchPriorityKeepsGameDirectoryBeforeRtpAndDoesNotBundleCommercialRtp() {
        // Engine mount order (SharedStatePrivate::init) adds the game directory "." first,
        // then RTP roots; game-bundled resources therefore win over RTP overlays.
        val privateRoot = temporaryFolder.newFolder("private-priority")
        val app = File(privateRoot, "RPGVXACE/app").apply { mkdirs() }
        File(app, "Graphics/System").mkdirs()
        File(app, "Graphics/System/Window.png").writeText("rtp")
        val game = temporaryFolder.newFolder("game-priority")
        File(game, "Graphics/System").mkdirs()
        File(game, "Graphics/System/Window.png").writeText("game")
        assertEquals(listOf(app), MkxpLaunchPreparation.selectRtpRoots(MkxpRgssVersion.RGSS3, privateRoot))
        assertEquals("game", File(game, "Graphics/System/Window.png").readText())
        // APK assets must not ship commercial RTP graphics/audio (only the bundled
        // soundfont sf.sf2 from the legacy module may remain under assets/rtp).
        val assets = File("src/main/assets")
        val commercial = assets.walkTopDown().filter { file ->
            file.isFile && file.parentFile?.name.equals("rtp", ignoreCase = true) &&
                file.name != "sf.sf2"
        }.toList()
        assertTrue("commercial RTP must not be bundled: $commercial", commercial.isEmpty())
    }
}
