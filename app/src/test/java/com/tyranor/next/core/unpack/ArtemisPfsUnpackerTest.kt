package com.tyranor.next.core.unpack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import java.nio.file.Files

class ArtemisPfsUnpackerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

    @Test
    fun applyAndroidSettingsWithUtf8BomKeepsSingleAndroidSection() {
        val ini = "[ANDROID]\nWIDTH = 1280\nHEIGHT = 720\nSIDECUT = 1\n[WINDOWS]\nWIDTH = 1600\nHEIGHT = 900\n"
        File(folder.root, "system.ini").writeBytes(utf8Bom + ini.toByteArray(Charsets.UTF_8))

        assertTrue(
            ArtemisPfsUnpacker.applyAndroidSettings(
                folder.root.absolutePath,
                ArtemisPfsUnpacker.AndroidSettings(resolution = "1920x1080"),
            ) == ArtemisPfsUnpacker.AndroidSettingsResult.APPLIED,
        )

        val resultBytes = File(folder.root, "system.ini").readBytes()
        assertTrue(resultBytes.take(3).toByteArray().contentEquals(utf8Bom))
        val result = String(resultBytes, Charsets.UTF_8)
        assertEquals(1, result.lines().count { it.trim().removePrefix("\uFEFF") == "[ANDROID]" })
        val androidStart = result.lines().indexOfFirst { it.trim().removePrefix("\uFEFF") == "[ANDROID]" }
        val nextHeader = result.lines().drop(androidStart + 1).indexOfFirst { it.trim().startsWith("[") }
        val androidLines = if (nextHeader < 0) {
            result.lines().subList(androidStart + 1, result.lines().size)
        } else {
            result.lines().subList(androidStart + 1, androidStart + 1 + nextHeader)
        }
        assertEquals(1, androidLines.count { it.startsWith("WIDTH") })
        assertTrue("WIDTH = 1920" in androidLines)
        assertTrue(result.contains("[WINDOWS]\nWIDTH = 1600\nHEIGHT = 900"))
    }

    @Test
    fun basePatchReadsWindowsResolutionFromBomPrefixedFirstLine() {
        val originalIni = "[WINDOWS]\nWIDTH = 1600\nHEIGHT = 900\nCHARSET = UTF-8\n"
        writePfs(mapOf("system.ini" to (utf8Bom + originalIni.toByteArray(Charsets.UTF_8))))

        assertTrue(ArtemisPfsUnpacker.applyBasePatch(folder.root.absolutePath, force = true))

        val patched = File(folder.root, "system.ini").readText(Charsets.UTF_8)
        assertTrue(patched.contains("WIDTH = 1600"))
        assertTrue(patched.contains("HEIGHT = 900"))
        assertFalse(patched.startsWith("\uFEFF"))
    }

    @Test
    fun applyAndroidSettingsDetectsUtf8WithoutCharsetDeclaration() {
        val originalIni = "[ANDROID]\n; 中文注释\nBOOT = system/初回/first.iet\n"
        File(folder.root, "system.ini").writeBytes(originalIni.toByteArray(Charsets.UTF_8))

        assertTrue(
            ArtemisPfsUnpacker.applyAndroidSettings(
                folder.root.absolutePath,
                ArtemisPfsUnpacker.AndroidSettings(sideCut = "1"),
            ) == ArtemisPfsUnpacker.AndroidSettingsResult.APPLIED,
        )

        val result = File(folder.root, "system.ini").readText(Charsets.UTF_8)
        assertFalse(result.contains("CHARSET"))
        assertTrue(result.contains("; 中文注释"))
        assertTrue(result.contains("BOOT = system/初回/first.iet"))
    }

    @Test
    fun androidInheritsSystemCharsetOnceEvenWithoutOverrides() {
        val file = File(folder.root, "system.ini")
        file.writeText("[SYSTEM]\nCHARSET = UTF-8 ; script\n[ANDROID]\nBOOT = system/first.iet\n")
        repeat(2) {
            assertTrue(
                ArtemisPfsUnpacker.applyAndroidSettings(
                    folder.root.absolutePath,
                    ArtemisPfsUnpacker.AndroidSettings(),
                ) == ArtemisPfsUnpacker.AndroidSettingsResult.APPLIED,
            )
        }
        val android = file.readText().substringAfter("[ANDROID]")
        assertEquals(1, android.lines().count { it == "CHARSET = UTF-8" })
    }

    @Test
    fun androidCharsetTakesPriorityOverSystemCharset() {
        val file = File(folder.root, "system.ini")
        file.writeText("[SYSTEM]\nCHARSET = UTF-8\n[ANDROID]\nCHARSET = Shift_JIS\n")
        assertTrue(
            ArtemisPfsUnpacker.applyAndroidSettings(
                folder.root.absolutePath,
                ArtemisPfsUnpacker.AndroidSettings(sideCut = "1"),
            ) == ArtemisPfsUnpacker.AndroidSettingsResult.APPLIED,
        )
        val android = file.readText().substringAfter("[ANDROID]")
        assertEquals(listOf("CHARSET = Shift_JIS"), android.lines().filter { it.startsWith("CHARSET") })
    }

    @Test
    fun needsBasePatchRecognizesShiftJisBootPath() {
        val sjis = Charset.forName("Shift_JIS")
        val ini = "[ANDROID]\nCHARSET = Shift_JIS\nBOOT = system/日本語/first.iet\n"
        File(folder.root, "system.ini").writeBytes(ini.toByteArray(sjis))
        File(folder.root, "root.pfs").writeBytes(byteArrayOf(0x70, 0x66, 0x37))
        listOf("system/日本語/first.iet", "system/init.lua", "system/table/list_android.tbl").forEach {
            File(folder.root, it).apply {
                parentFile?.mkdirs()
                writeText("stub")
            }
        }

        assertFalse(ArtemisPfsUnpacker.needsBasePatch(folder.root.absolutePath))
    }

    @Test
    fun needsBasePatchReadsBootPathWithCrLineEndings() {
        val ini = "[ANDROID]\rCHARSET = UTF-8\rBOOT = system/日本語/first.iet\r"
        File(folder.root, "system.ini").writeBytes(ini.toByteArray(Charsets.UTF_8))
        File(folder.root, "root.pfs").writeBytes(byteArrayOf(0x70, 0x66, 0x37))
        listOf("system/日本語/first.iet", "system/init.lua", "system/table/list_android.tbl").forEach {
            File(folder.root, it).apply {
                parentFile?.mkdirs()
                writeText("stub")
            }
        }

        assertFalse(ArtemisPfsUnpacker.needsBasePatch(folder.root.absolutePath))
    }

    @Test
    fun applyAndroidSettingsWithCrLineEndingsKeepsSingleAndroidSection() {
        val ini = "[ANDROID]\rWIDTH = 1280\rHEIGHT = 720\r[WINDOWS]\rWIDTH = 1600\r"
        File(folder.root, "system.ini").writeBytes(ini.toByteArray(Charsets.UTF_8))

        assertTrue(
            ArtemisPfsUnpacker.applyAndroidSettings(
                folder.root.absolutePath,
                ArtemisPfsUnpacker.AndroidSettings(resolution = "1920x1080"),
            ) == ArtemisPfsUnpacker.AndroidSettingsResult.APPLIED,
        )

        val result = File(folder.root, "system.ini").readText(Charsets.UTF_8)
        assertEquals(1, result.lines().count { it.trim() == "[ANDROID]" })
        assertTrue(result.contains("WIDTH = 1920"))
    }

    @Test
    fun applyAndroidSettingsKeepsShiftJisContentIntact() {
        val sjis = Charset.forName("Shift_JIS")
        val originalIni = "[ANDROID]\n; 日本語コメント\nWIDTH = 1280\n"
        File(folder.root, "system.ini").writeBytes(originalIni.toByteArray(sjis))

        assertTrue(
            ArtemisPfsUnpacker.applyAndroidSettings(
                folder.root.absolutePath,
                ArtemisPfsUnpacker.AndroidSettings(sideCut = "1"),
            ) == ArtemisPfsUnpacker.AndroidSettingsResult.APPLIED,
        )

        val result = String(File(folder.root, "system.ini").readBytes(), sjis)
        assertTrue(result.contains("; 日本語コメント"))
    }

    @Test
    fun applyBasePatchNormalizesSingleNonRootPfsFamilyAndKeepsBak() {
        val ini = "[WINDOWS]\nWIDTH = 1280\nHEIGHT = 720\nBOOT = system/first.iet\n"
        writePfs(
            mapOf(
                "system.ini" to ini.toByteArray(Charsets.UTF_8),
                "system/first.iet" to "boot".toByteArray(Charsets.UTF_8),
                "system/init.lua" to "\tgame.os\t\t= nm\n".toByteArray(Charsets.UTF_8),
                "system/table/list_android.tbl" to "config_tablet=0\n".toByteArray(Charsets.UTF_8),
            ),
            fileName = "hamidashi.pfs",
        )
        File(folder.root, "hamidashi.pfs.000").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
        File(folder.root, "hamidashi.pfs.020").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
        val bakFile = File(folder.root, "hamidashi.pfs.bak").apply { writeText("backup") }

        assertTrue(ArtemisPfsUnpacker.needsBasePatch(folder.root.absolutePath))
        assertTrue(ArtemisPfsUnpacker.applyBasePatch(folder.root.absolutePath))

        assertTrue(File(folder.root, "root.pfs").isFile)
        assertTrue(File(folder.root, "root.pfs.000").isFile)
        assertTrue(File(folder.root, "root.pfs.020").isFile)
        assertFalse(File(folder.root, "hamidashi.pfs").exists())
        assertFalse(File(folder.root, "hamidashi.pfs.000").exists())
        assertFalse(File(folder.root, "hamidashi.pfs.020").exists())
        assertTrue(bakFile.isFile)
        assertEquals("backup", bakFile.readText())
        assertFalse(ArtemisPfsUnpacker.needsBasePatch(folder.root.absolutePath))
    }

    @Test
    fun applyWindowsEnvPatchNormalizesSingleNonRootPfsFamilyAndRewritesGameOs() {
        writePfs(
            mapOf("system/init.lua" to "function init()\n\tgame.os\t\t= nm\nend\n".toByteArray(Charsets.UTF_8)),
            fileName = "hamidashi.pfs",
        )
        File(folder.root, "hamidashi.pfs.000").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
        val bakFile = File(folder.root, "hamidashi.pfs.bak").apply { writeText("backup") }

        assertTrue(ArtemisPfsUnpacker.applyWindowsEnvPatch(folder.root.absolutePath))

        assertTrue(File(folder.root, "root.pfs").isFile)
        assertTrue(File(folder.root, "root.pfs.000").isFile)
        assertFalse(File(folder.root, "hamidashi.pfs").exists())
        assertFalse(File(folder.root, "hamidashi.pfs.000").exists())
        assertTrue(bakFile.isFile)
        val initLua = File(folder.root, "system/init.lua").readText(Charsets.UTF_8)
        assertTrue(initLua.contains("game.os = \"windows\""))
    }

    @Test
    fun needsBasePatchReturnsTrueWhenOnlyNonRootPfsFamilyExistsEvenWithStartupFiles() {
        val ini = "[ANDROID]\nBOOT = system/first.iet\n"
        File(folder.root, "system.ini").writeBytes(ini.toByteArray(Charsets.UTF_8))
        File(folder.root, "hamidashi.pfs").writeBytes(byteArrayOf(0x70, 0x66, 0x37))
        listOf("system/first.iet", "system/init.lua", "system/table/list_android.tbl").forEach {
            File(folder.root, it).apply {
                parentFile?.mkdirs()
                writeText("stub")
            }
        }

        assertTrue(ArtemisPfsUnpacker.needsBasePatch(folder.root.absolutePath))
    }

    @Test
    fun existingRootPfsPreventsRenamingAnotherPfsFamily() {
        val ini = "[ANDROID]\nBOOT = system/first.iet\n"
        File(folder.root, "system.ini").writeBytes(ini.toByteArray(Charsets.UTF_8))
        File(folder.root, "root.pfs").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
        File(folder.root, "extra.pfs").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
        listOf("system/first.iet", "system/init.lua", "system/table/list_android.tbl").forEach {
            File(folder.root, it).apply {
                parentFile?.mkdirs()
                writeText("stub")
            }
        }

        assertFalse(ArtemisPfsUnpacker.needsBasePatch(folder.root.absolutePath))
        assertTrue(ArtemisPfsUnpacker.applyWindowsEnvPatch(folder.root.absolutePath))
        assertTrue(File(folder.root, "root.pfs").isFile)
        assertTrue(File(folder.root, "extra.pfs").isFile)
    }

    @Test
    fun multipleNonRootPfsFamiliesAreNotRenamed() {
        val ini = "[ANDROID]\nBOOT = system/first.iet\n"
        File(folder.root, "system.ini").writeBytes(ini.toByteArray(Charsets.UTF_8))
        File(folder.root, "a.pfs").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
        File(folder.root, "b.pfs").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
        listOf("system/first.iet", "system/init.lua", "system/table/list_android.tbl").forEach {
            File(folder.root, it).apply {
                parentFile?.mkdirs()
                writeText("stub")
            }
        }

        assertFalse(ArtemisPfsUnpacker.needsBasePatch(folder.root.absolutePath))
        assertTrue(ArtemisPfsUnpacker.applyBasePatch(folder.root.absolutePath, force = true))
        assertTrue(ArtemisPfsUnpacker.applyWindowsEnvPatch(folder.root.absolutePath))
        assertTrue(File(folder.root, "a.pfs").isFile)
        assertTrue(File(folder.root, "b.pfs").isFile)
        assertFalse(File(folder.root, "root.pfs").exists())
    }

    @Test
    fun dottedStemAndUppercasePfsFamilyNormalizeTogether() {
        writePfs(
            mapOf("system/init.lua" to "\tgame.os\t\t= nm\n".toByteArray(Charsets.UTF_8)),
            fileName = "Foo.Bar.PFS",
        )
        File(folder.root, "Foo.Bar.PFS.000").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))

        assertTrue(ArtemisPfsUnpacker.needsBasePatch(folder.root.absolutePath))
        assertTrue(ArtemisPfsUnpacker.applyWindowsEnvPatch(folder.root.absolutePath))

        assertTrue(File(folder.root, "root.pfs").isFile)
        assertTrue(File(folder.root, "root.pfs.000").isFile)
        assertFalse(File(folder.root, "Foo.Bar.PFS").exists())
        assertFalse(File(folder.root, "Foo.Bar.PFS.000").exists())
        assertTrue(File(folder.root, "system/init.lua").readText(Charsets.UTF_8).contains("game.os = \"windows\""))
    }

    @Test
    fun doubleSuffixAndBareDotPfsAreIgnored() {
        val ini = "[ANDROID]\nBOOT = system/first.iet\n"
        File(folder.root, "system.ini").writeBytes(ini.toByteArray(Charsets.UTF_8))
        File(folder.root, "foo.pfs.pfs").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
        File(folder.root, ".pfs").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
        listOf("system/first.iet", "system/init.lua", "system/table/list_android.tbl").forEach {
            File(folder.root, it).apply {
                parentFile?.mkdirs()
                writeText("stub")
            }
        }

        assertFalse(ArtemisPfsUnpacker.needsBasePatch(folder.root.absolutePath))
        assertTrue(ArtemisPfsUnpacker.applyBasePatch(folder.root.absolutePath, force = true))
        assertTrue(File(folder.root, "foo.pfs.pfs").isFile)
        assertTrue(File(folder.root, ".pfs").isFile)
        assertFalse(File(folder.root, "root.pfs.pfs").exists())
    }

    @Test
    fun directoryTargetAndDuplicateLowercaseTargetsSkipNormalization() {
        val ini = "[ANDROID]\nBOOT = system/first.iet\n"
        File(folder.root, "system.ini").writeBytes(ini.toByteArray(Charsets.UTF_8))
        File(folder.root, "hamidashi.pfs").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
        File(folder.root, "root.pfs").mkdir()
        listOf("system/first.iet", "system/init.lua", "system/table/list_android.tbl").forEach {
            File(folder.root, it).apply {
                parentFile?.mkdirs()
                writeText("stub")
            }
        }

        assertFalse(ArtemisPfsUnpacker.needsBasePatch(folder.root.absolutePath))
        assertTrue(ArtemisPfsUnpacker.applyBasePatch(folder.root.absolutePath, force = true))
        assertTrue(File(folder.root, "hamidashi.pfs").isFile)
        assertTrue(File(folder.root, "root.pfs").isDirectory)

        val secondDir = folder.newFolder("dup-case")
        File(secondDir, "system.ini").writeBytes(ini.toByteArray(Charsets.UTF_8))
        File(secondDir, "Hamidashi.pfs").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
        File(secondDir, "hamidashi.pfs").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
        listOf("system/first.iet", "system/init.lua", "system/table/list_android.tbl").forEach {
            File(secondDir, it).apply {
                parentFile?.mkdirs()
                writeText("stub")
            }
        }
        // Only meaningful on case-sensitive filesystems where both spellings map to distinct files.
        val upperPfs = File(secondDir, "Hamidashi.pfs")
        val lowerPfs = File(secondDir, "hamidashi.pfs")
        if (upperPfs.isFile && lowerPfs.isFile && !Files.isSameFile(upperPfs.toPath(), lowerPfs.toPath())) {
            assertFalse(ArtemisPfsUnpacker.needsBasePatch(secondDir.absolutePath))
            assertTrue(ArtemisPfsUnpacker.applyWindowsEnvPatch(secondDir.absolutePath))
            assertFalse(File(secondDir, "root.pfs").exists())
        }
    }

    @Test
    fun pendingNormalizationJournalResumesInterruptedMixedFamily() {
        val ini = "[WINDOWS]\nWIDTH = 1280\nHEIGHT = 720\nBOOT = system/first.iet\n"
        writePfs(
            mapOf(
                "system.ini" to ini.toByteArray(Charsets.UTF_8),
                "system/first.iet" to "boot".toByteArray(Charsets.UTF_8),
                "system/init.lua" to "\tgame.os\t\t= nm\n".toByteArray(Charsets.UTF_8),
                "system/table/list_android.tbl" to "config_tablet=0\n".toByteArray(Charsets.UTF_8),
            ),
            fileName = "root.pfs",
        )
        File(folder.root, "hamidashi.pfs.000").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
        val journal = File(folder.root, ".tyranor-artemis-pfs-normalize.journal")
        journal.writeText("v1\nhamidashi.pfs\troot.pfs\nhamidashi.pfs.000\troot.pfs.000\n", Charsets.UTF_8)

        assertTrue(ArtemisPfsUnpacker.needsBasePatch(folder.root.absolutePath))
        assertTrue(ArtemisPfsUnpacker.applyBasePatch(folder.root.absolutePath))

        assertTrue(File(folder.root, "root.pfs").isFile)
        assertTrue(File(folder.root, "root.pfs.000").isFile)
        assertFalse(File(folder.root, "hamidashi.pfs.000").exists())
        assertFalse(journal.exists())
        assertFalse(ArtemisPfsUnpacker.needsBasePatch(folder.root.absolutePath))
    }

    @Test
    fun pendingNormalizationJournalFailsClosedOnConflictAndPreservesJournal() {
        File(folder.root, "root.pfs").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
        File(folder.root, "hamidashi.pfs.000").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
        File(folder.root, "root.pfs.000").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
        val journal = File(folder.root, ".tyranor-artemis-pfs-normalize.journal")
        journal.writeText("v1\nhamidashi.pfs\troot.pfs\nhamidashi.pfs.000\troot.pfs.000\n", Charsets.UTF_8)

        assertTrue(ArtemisPfsUnpacker.needsBasePatch(folder.root.absolutePath))
        assertFalse(ArtemisPfsUnpacker.applyBasePatch(folder.root.absolutePath))
        assertFalse(ArtemisPfsUnpacker.applyWindowsEnvPatch(folder.root.absolutePath))
        assertTrue(journal.isFile)
        assertTrue(File(folder.root, "hamidashi.pfs.000").isFile)
        assertTrue(File(folder.root, "root.pfs.000").isFile)
    }

    @Test
    fun pendingNormalizationJournalFailsClosedOnMissingVolume() {
        File(folder.root, "root.pfs").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
        val journal = File(folder.root, ".tyranor-artemis-pfs-normalize.journal")
        journal.writeText("v1\nhamidashi.pfs\troot.pfs\nhamidashi.pfs.000\troot.pfs.000\n", Charsets.UTF_8)

        assertTrue(ArtemisPfsUnpacker.needsBasePatch(folder.root.absolutePath))
        assertFalse(ArtemisPfsUnpacker.applyBasePatch(folder.root.absolutePath))
        assertTrue(journal.isFile)
    }

    @Test
    fun corruptedNormalizationJournalFailsClosedAndStaysPending() {
        File(folder.root, "hamidashi.pfs").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
        val journal = File(folder.root, ".tyranor-artemis-pfs-normalize.journal")
        journal.writeText("corrupted\n", Charsets.UTF_8)

        assertTrue(ArtemisPfsUnpacker.needsBasePatch(folder.root.absolutePath))
        assertFalse(ArtemisPfsUnpacker.applyBasePatch(folder.root.absolutePath))
        assertTrue(journal.isFile)
    }

    @Test
    fun normalizationJournalRejectsInvalidInvariants() {
        val invalidJournals = listOf(
            "mismatched-suffix" to "v1\nhamidashi.pfs.000\troot.pfs\n",
            "mixed-stems" to "v1\na.pfs\troot.pfs\nb.pfs.000\troot.pfs.000\n",
            "uppercase-target" to "v1\nhamidashi.pfs\tROOT.pfs\n",
            "case-insensitive-duplicate" to "v1\nHamidashi.pfs\troot.pfs\nhamidashi.pfs\troot.pfs\n",
        )
        for ((name, content) in invalidJournals) {
            val dir = folder.newFolder(name)
            File(dir, "hamidashi.pfs").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
            val journal = File(dir, ".tyranor-artemis-pfs-normalize.journal")
            journal.writeText(content, Charsets.UTF_8)

            assertTrue(name, ArtemisPfsUnpacker.needsBasePatch(dir.absolutePath))
            assertFalse(name, ArtemisPfsUnpacker.applyBasePatch(dir.absolutePath))
            assertTrue(name, journal.isFile)
        }
    }

    @Test
    fun artifactAndPfsArchiveHelpersMatchExpectedNames() {
        assertTrue(ArtemisPfsUnpacker.isNormalizationArtifactName(".tyranor-artemis-pfs-normalize.journal"))
        assertTrue(ArtemisPfsUnpacker.isNormalizationArtifactName(".TYRANOR-ARTEMIS-PFS-NORMALIZE.JOURNAL"))
        assertTrue(ArtemisPfsUnpacker.isNormalizationArtifactName(".tyranor-pfs-journal-12345.tmp"))
        assertFalse(ArtemisPfsUnpacker.isNormalizationArtifactName("saveg.dat"))
        assertFalse(ArtemisPfsUnpacker.isNormalizationArtifactName("system.dat"))

        assertTrue(ArtemisPfsUnpacker.isPfsArchiveName("hamidashi.pfs.000"))
        assertTrue(ArtemisPfsUnpacker.isPfsArchiveName("root.pfs"))
        assertFalse(ArtemisPfsUnpacker.isPfsArchiveName("saveg.dat"))
        assertFalse(ArtemisPfsUnpacker.isPfsArchiveName("system.dat"))
    }

    @Test
    fun unsafeJournalCharactersInPfsNameSkipNormalizationWithoutJournal() {
        val ini = "[ANDROID]\nBOOT = system/first.iet\n"
        val unsafeNames = listOf("a\tb.pfs", "a\\b.pfs", "a\nb.pfs")
        for ((index, unsafeName) in unsafeNames.withIndex()) {
            val dir = folder.newFolder("unsafe-$index")
            val archive = File(dir, unsafeName)
            val created = runCatching {
                archive.writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))
                true
            }.getOrDefault(false)
            if (!created || !archive.isFile) continue

            File(dir, "system.ini").writeBytes(ini.toByteArray(Charsets.UTF_8))
            listOf("system/first.iet", "system/init.lua", "system/table/list_android.tbl").forEach {
                File(dir, it).apply {
                    parentFile?.mkdirs()
                    writeText("stub")
                }
            }

            assertFalse(unsafeName, ArtemisPfsUnpacker.needsBasePatch(dir.absolutePath))
            assertTrue(unsafeName, ArtemisPfsUnpacker.applyBasePatch(dir.absolutePath, force = true))
            assertTrue(unsafeName, archive.isFile)
            assertFalse(unsafeName, File(dir, "root.pfs").exists())
            assertFalse(unsafeName, File(dir, ".tyranor-artemis-pfs-normalize.journal").exists())
        }
    }

    @Test
    fun oversizedNormalizationFamilySkipsWithoutLeavingUnreadableJournal() {
        val ini = "[ANDROID]\nBOOT = system/first.iet\n"
        val stem = "a".repeat(220)
        File(folder.root, "system.ini").writeBytes(ini.toByteArray(Charsets.UTF_8))
        listOf("system/first.iet", "system/init.lua", "system/table/list_android.tbl").forEach {
            File(folder.root, it).apply {
                parentFile?.mkdirs()
                writeText("stub")
            }
        }
        val stub = byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0)
        File(folder.root, "$stem.pfs").writeBytes(stub)
        for (i in 0..298) {
            File(folder.root, "$stem.pfs.${i.toString().padStart(3, '0')}").writeBytes(stub)
        }

        assertFalse(ArtemisPfsUnpacker.needsBasePatch(folder.root.absolutePath))
        assertTrue(ArtemisPfsUnpacker.applyBasePatch(folder.root.absolutePath, force = true))
        assertTrue(File(folder.root, "$stem.pfs").isFile)
        assertFalse(File(folder.root, "root.pfs").exists())
        assertFalse(File(folder.root, ".tyranor-artemis-pfs-normalize.journal").exists())
    }

    @Test
    fun hasPendingNormalizationJournalDetectsFilesAndDirectories() {
        assertFalse(ArtemisPfsUnpacker.hasPendingNormalizationJournal(null))
        assertFalse(ArtemisPfsUnpacker.hasPendingNormalizationJournal(""))
        assertFalse(ArtemisPfsUnpacker.hasPendingNormalizationJournal("content://com.example/tree"))
        assertFalse(ArtemisPfsUnpacker.hasPendingNormalizationJournal(folder.root.absolutePath))

        val corruptDir = folder.newFolder("corrupt-journal")
        File(corruptDir, ".tyranor-artemis-pfs-normalize.journal").writeText("corrupted\n", Charsets.UTF_8)
        assertTrue(ArtemisPfsUnpacker.hasPendingNormalizationJournal(corruptDir.absolutePath))

        val dirJournal = folder.newFolder("dir-journal")
        File(dirJournal, ".tyranor-artemis-pfs-normalize.journal").mkdir()
        assertTrue(ArtemisPfsUnpacker.hasPendingNormalizationJournal(dirJournal.absolutePath))
    }

    @Test
    fun basePatchFollowedByWindowsEnvPatchKeepsRootPfsAndGameOsWindows() {
        val ini = "[WINDOWS]\nWIDTH = 1920\nHEIGHT = 1080\nBOOT = system/first.iet\n"
        writePfs(
            mapOf(
                "system.ini" to ini.toByteArray(Charsets.UTF_8),
                "system/first.iet" to "boot".toByteArray(Charsets.UTF_8),
                "system/init.lua" to "\tgame.os\t\t= nm\n".toByteArray(Charsets.UTF_8),
                "system/table/list_windows.tbl" to "config_tablet=0\n".toByteArray(Charsets.UTF_8),
            ),
            fileName = "hamidashi.pfs",
        )

        assertTrue(ArtemisPfsUnpacker.applyBasePatch(folder.root.absolutePath))
        assertTrue(ArtemisPfsUnpacker.applyWindowsEnvPatch(folder.root.absolutePath))

        assertTrue(File(folder.root, "root.pfs").isFile)
        assertTrue(File(folder.root, "system/table/list_android.tbl").isFile)
        assertTrue(File(folder.root, "system/init.lua").readText(Charsets.UTF_8).contains("game.os = \"windows\""))
        assertFalse(ArtemisPfsUnpacker.needsBasePatch(folder.root.absolutePath))
    }

    @Test
    fun applyWindowsEnvPatchRewritesCrlfGameOsLineIdempotently() {
        val original = "function init()\r\n\tgame.os\t\t= nm\r\nend\r\n"
        writePfs(
            mapOf("system/init.lua" to original.toByteArray(Charsets.UTF_8)),
            fileName = "root.pfs",
        )

        assertTrue(ArtemisPfsUnpacker.applyWindowsEnvPatch(folder.root.absolutePath))
        val expected = "function init()\r\ngame.os = \"windows\"\r\nend\r\n"
        assertEquals(expected, File(folder.root, "system/init.lua").readText(Charsets.UTF_8))

        assertTrue(ArtemisPfsUnpacker.applyWindowsEnvPatch(folder.root.absolutePath))
        assertEquals(expected, File(folder.root, "system/init.lua").readText(Charsets.UTF_8))
    }

    @Test
    fun renameOnlyBasePatchPreservesExistingWindowsEnvPatchAndStartupFiles() {
        val patchedInit = "function init()\ngame.os = \"windows\"\nend\n"
        val ini = "[ANDROID]\nBOOT = system/first.iet\n"
        File(folder.root, "system.ini").writeBytes(ini.toByteArray(Charsets.UTF_8))
        File(folder.root, "system/init.lua").apply {
            parentFile?.mkdirs()
            writeText(patchedInit, Charsets.UTF_8)
        }
        listOf("system/first.iet", "system/table/list_android.tbl").forEach {
            File(folder.root, it).apply {
                parentFile?.mkdirs()
                writeText("stub")
            }
        }
        writePfs(
            mapOf(
                "system.ini" to "[ANDROID]\nBOOT = system/first.iet\n".toByteArray(Charsets.UTF_8),
                "system/init.lua" to "\tgame.os\t\t= nm\n".toByteArray(Charsets.UTF_8),
            ),
            fileName = "hamidashi.pfs",
        )
        File(folder.root, "hamidashi.pfs.000").writeBytes(byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0))

        assertTrue(ArtemisPfsUnpacker.needsBasePatch(folder.root.absolutePath))
        assertTrue(ArtemisPfsUnpacker.applyBasePatch(folder.root.absolutePath))

        assertTrue(File(folder.root, "root.pfs").isFile)
        assertTrue(File(folder.root, "root.pfs.000").isFile)
        assertEquals(patchedInit, File(folder.root, "system/init.lua").readText(Charsets.UTF_8))
        assertFalse(ArtemisPfsUnpacker.needsBasePatch(folder.root.absolutePath))
    }

    @Test
    fun pendingNormalizationJournalFailsClosedWhenDiskHasUnrecordedPfsVolume() {
        val stub = byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0)
        File(folder.root, "root.pfs").writeBytes(stub)
        File(folder.root, "hamidashi.pfs.000").writeBytes(stub)
        val journal = File(folder.root, ".tyranor-artemis-pfs-normalize.journal")
        journal.writeText("v1\nhamidashi.pfs\troot.pfs\n", Charsets.UTF_8)

        assertTrue(ArtemisPfsUnpacker.needsBasePatch(folder.root.absolutePath))
        assertFalse(ArtemisPfsUnpacker.applyBasePatch(folder.root.absolutePath))
        assertFalse(ArtemisPfsUnpacker.applyWindowsEnvPatch(folder.root.absolutePath))
        assertTrue(journal.isFile)
        assertTrue(File(folder.root, "root.pfs").isFile)
        assertTrue(File(folder.root, "hamidashi.pfs.000").isFile)
    }

    @Test
    fun resumeBlocksCaseMismatchedSourceAndKeepsJournalWithoutDataLoss() {
        val sourceBytes = byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0, 1)
        val targetBytes = byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0, 2)
        val source = File(folder.root, "hamidashi.pfs").apply { writeBytes(sourceBytes) }
        val target = File(folder.root, "root.pfs").apply { writeBytes(targetBytes) }
        val journal = File(folder.root, ".tyranor-artemis-pfs-normalize.journal")
        journal.writeText("v1\nHamidashi.pfs\troot.pfs\n", Charsets.UTF_8)

        assertTrue(ArtemisPfsUnpacker.needsBasePatch(folder.root.absolutePath))
        assertFalse(ArtemisPfsUnpacker.resumePendingNormalization(folder.root))
        assertFalse(ArtemisPfsUnpacker.applyBasePatch(folder.root.absolutePath))
        assertFalse(ArtemisPfsUnpacker.applyWindowsEnvPatch(folder.root.absolutePath))
        assertTrue(journal.isFile)
        assertTrue(source.isFile && source.readBytes().contentEquals(sourceBytes))
        assertTrue(target.isFile && target.readBytes().contentEquals(targetBytes))
    }

    @Test
    fun resumeBlocksWhenNewPfsVolumeAppearsDuringRenameAndKeepsJournal() {
        val stub = byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0)
        File(folder.root, "game.pfs").writeBytes(stub)
        File(folder.root, "game.pfs.000").writeBytes(stub)
        val journal = File(folder.root, ".tyranor-artemis-pfs-normalize.journal")
        journal.writeText("v1\ngame.pfs\troot.pfs\ngame.pfs.000\troot.pfs.000\n", Charsets.UTF_8)
        var injected = false

        val resumed = ArtemisPfsUnpacker.resumePendingNormalization(folder.root) {
            if (!injected) {
                injected = true
                File(folder.root, "game.pfs.001").writeBytes(stub)
            }
        }

        assertFalse(resumed)
        assertTrue(journal.isFile)
        assertTrue(File(folder.root, "game.pfs.001").isFile)
        assertTrue(File(folder.root, "root.pfs").isFile)
        assertTrue(File(folder.root, "root.pfs.000").isFile)
    }

    @Test
    fun resumeFailsClosedWhenDirectoryListingFailsAfterMove() {
        for (failWithException in listOf(false, true)) {
            val label = if (failWithException) "throw" else "null"
            val dir = folder.newFolder("resume-list-fail-$label")
            val stub = byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0)
            File(dir, "game.pfs").writeBytes(stub)
            File(dir, "game.pfs.000").writeBytes(stub)
            val journal = File(dir, ".tyranor-artemis-pfs-normalize.journal")
            journal.writeText("v1\ngame.pfs\troot.pfs\ngame.pfs.000\troot.pfs.000\n", Charsets.UTF_8)
            val faultyDir = FaultyListingFile(dir, failOnCall = 2, failWithException = failWithException)

            assertFalse(label, ArtemisPfsUnpacker.resumePendingNormalization(faultyDir))
            assertTrue(label, journal.isFile)
            assertTrue(label, File(dir, "root.pfs").isFile)
            assertTrue(label, File(dir, "root.pfs.000").isFile)
            assertFalse(label, File(dir, "game.pfs").exists())
            assertFalse(label, File(dir, "game.pfs.000").exists())

            assertTrue(label, ArtemisPfsUnpacker.resumePendingNormalization(dir))
            assertFalse(label, journal.exists())
        }
    }

    @Test
    fun renameFailsClosedWhenDirectoryListingFailsAfterMove() {
        for (failWithException in listOf(false, true)) {
            val label = if (failWithException) "throw" else "null"
            val dir = folder.newFolder("rename-list-fail-$label")
            val stub = byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0)
            File(dir, "game.pfs").writeBytes(stub)
            File(dir, "game.pfs.000").writeBytes(stub)
            val journal = File(dir, ".tyranor-artemis-pfs-normalize.journal")
            val faultyDir = FaultyListingFile(dir, failOnCall = 3, failWithException = failWithException)

            assertFalse(label, ArtemisPfsUnpacker.normalizeSinglePfsFamilyToRoot(faultyDir))
            assertTrue(label, journal.isFile)
            assertTrue(label, File(dir, "root.pfs").isFile)
            assertTrue(label, File(dir, "root.pfs.000").isFile)
            assertFalse(label, File(dir, "game.pfs").exists())
            assertFalse(label, File(dir, "game.pfs.000").exists())

            assertTrue(label, ArtemisPfsUnpacker.normalizeSinglePfsFamilyToRoot(dir))
            assertFalse(label, journal.exists())
        }
    }

    @Test
    fun renameBlocksWhenNewPfsVolumeAppearsDuringRenameAndKeepsJournal() {
        val stub = byteArrayOf(0x70, 0x66, 0x37, 0, 0, 0, 0)
        File(folder.root, "game.pfs").writeBytes(stub)
        File(folder.root, "game.pfs.000").writeBytes(stub)
        val journal = File(folder.root, ".tyranor-artemis-pfs-normalize.journal")
        var injected = false

        val renamed = ArtemisPfsUnpacker.normalizeSinglePfsFamilyToRoot(folder.root) {
            if (!injected) {
                injected = true
                File(folder.root, "game.pfs.001").writeBytes(stub)
            }
        }

        assertFalse(renamed)
        assertTrue(journal.isFile)
        assertTrue(File(folder.root, "game.pfs.001").isFile)
        assertTrue(File(folder.root, "root.pfs").isFile)
        assertTrue(File(folder.root, "root.pfs.000").isFile)
    }

    @Test
    fun movePfsNoReplacePreservesTargetCreatedAfterPreflight() {
        val source = File(folder.root, "hamidashi.pfs").apply { writeText("source") }
        val target = File(folder.root, "root.pfs")

        val moved = ArtemisPfsUnpacker.movePfsNoReplace(source, target) {
            target.writeText("concurrent")
        }

        assertFalse(moved)
        assertEquals("source", source.readText())
        assertEquals("concurrent", target.readText())
    }

    @Test
    fun staleJournalTempIsCleanedAndFreshTempIsKept() {
        val stale = File(folder.root, ".tyranor-pfs-journal-stale.tmp").apply { writeText("old") }
        val movie = folder.newFolder("movie")
        val system = folder.newFolder("system")
        val staleExtract = File(movie, ".tyranor-extract-stale.tmp").apply { writeText("old") }
        val staleWrite = File(system, ".tyranor-write-stale.tmp").apply { writeText("old") }
        val fresh = File(movie, ".tyranor-extract-fresh.tmp").apply { writeText("new") }
        val symlinkTarget = File(folder.root, "outside.tmp").apply { writeText("keep") }
        val symlink = File(system, ".tyranor-write-link.tmp")
        val symlinkCreated = runCatching {
            Files.createSymbolicLink(symlink.toPath(), symlinkTarget.toPath())
        }.isSuccess
        stale.setLastModified(System.currentTimeMillis() - 10 * 60 * 1000)
        staleExtract.setLastModified(System.currentTimeMillis() - 10 * 60 * 1000)
        staleWrite.setLastModified(System.currentTimeMillis() - 10 * 60 * 1000)

        assertTrue(ArtemisPfsUnpacker.applyWindowsEnvPatch(folder.root.absolutePath))

        assertFalse(stale.exists())
        assertFalse(staleExtract.exists())
        assertFalse(staleWrite.exists())
        assertTrue(fresh.isFile)
        if (symlinkCreated) {
            assertTrue(Files.isSymbolicLink(symlink.toPath()))
            assertTrue(symlinkTarget.isFile)
        }
    }

    @Test
    fun applyAndroidSettingsReportsPendingNormalizationJournal() {
        File(folder.root, "system.ini").writeText("[ANDROID]\n")
        File(folder.root, ".tyranor-artemis-pfs-normalize.journal").writeText("corrupted\n")

        assertEquals(
            ArtemisPfsUnpacker.AndroidSettingsResult.NORMALIZATION_BLOCKED,
            ArtemisPfsUnpacker.applyAndroidSettings(
                folder.root.absolutePath,
                ArtemisPfsUnpacker.AndroidSettings(),
            ),
        )
    }

    @Test
    fun literalSystemIniLikeLuaEntryIsNotPatchedAsSystemIni() {
        writePfs(
            mapOf(
                "system.ini" to "[ANDROID]\nBOOT = system/first.iet\n".toByteArray(Charsets.UTF_8),
                "system/foo_system.ini.lua" to "keep-literal-content".toByteArray(Charsets.UTF_8),
            ),
            fileName = "root.pfs",
        )

        assertTrue(ArtemisPfsUnpacker.applyBasePatch(folder.root.absolutePath, force = true))
        assertEquals("keep-literal-content", File(folder.root, "system/foo_system.ini.lua").readText())
    }

    private fun writePfs(entries: Map<String, ByteArray>, fileName: String = "data.pfs") {
        val table = ByteArrayOutputStream()
        writeIntLE(table, entries.size)
        var dataOffset = 7 + 4 + entries.entries.sumOf { it.key.toByteArray(Charsets.UTF_8).size + 16 }
        val payload = ByteArrayOutputStream()
        for ((name, bytes) in entries) {
            val nameBytes = name.toByteArray(Charsets.UTF_8)
            writeIntLE(table, nameBytes.size)
            table.write(nameBytes)
            writeIntLE(table, 0)
            writeIntLE(table, dataOffset)
            writeIntLE(table, bytes.size)
            payload.write(bytes)
            dataOffset += bytes.size
        }
        val file = File(folder.root, fileName)
        file.writeBytes(
            byteArrayOf(0x70, 0x66, 0x37) +
                ByteArrayOutputStream().apply { writeIntLE(this, table.size()) }.toByteArray() +
                table.toByteArray() +
                payload.toByteArray(),
        )
    }

    private fun writeIntLE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value shr 8) and 0xFF)
        out.write((value shr 16) and 0xFF)
        out.write((value shr 24) and 0xFF)
    }

    private class FaultyListingFile(
        private val dir: File,
        private val failOnCall: Int,
        private val failWithException: Boolean,
    ) : File(dir.path) {
        private var listCalls = 0

        override fun listFiles(): Array<File>? {
            listCalls++
            if (listCalls == failOnCall) {
                if (failWithException) throw SecurityException("simulated listing failure")
                return null
            }
            return dir.listFiles()
        }
    }
}
