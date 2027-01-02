package com.tyranor.next.core.engine.mkxp

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class MkxpRgssModeTest {
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("mkxp-rgss-mode").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun detectsThreeUpstreamScriptExtensions() {
        writeIni("Scripts=Data\\Scripts.rvdata2")
        assertEquals(
            MkxpRgssDetection.Resolved(MkxpRgssVersion.RGSS3, MkxpRgssEvidence.SCRIPTS_RVDATA2),
            MkxpRgssMode.detect(dir),
        )
        writeIni("Scripts=Data\\Scripts.rvdata")
        assertEquals(
            MkxpRgssDetection.Resolved(MkxpRgssVersion.RGSS2, MkxpRgssEvidence.SCRIPTS_RVDATA),
            MkxpRgssMode.detect(dir),
        )
        writeIni("Scripts=Data\\Scripts.rxdata")
        assertEquals(
            MkxpRgssDetection.Resolved(MkxpRgssVersion.RGSS1, MkxpRgssEvidence.SCRIPTS_OTHER_EXTENSION),
            MkxpRgssMode.detect(dir),
        )
    }

    @Test
    fun missingScriptsDefaultsToRgss1LikeUpstream() {
        writeIni(null)
        assertEquals(
            MkxpRgssDetection.Resolved(MkxpRgssVersion.RGSS1, MkxpRgssEvidence.SCRIPTS_MISSING),
            MkxpRgssMode.detect(dir),
        )
    }

    @Test
    fun missingGameIniIsTypedFailureEvenWithMetadataHint() {
        assertEquals(MkxpRgssDetection.MissingGameIni, MkxpRgssMode.detect(dir, MkxpRgssVersion.RGSS3))
    }

    @Test
    fun metadataHintMatchResolvesAndMismatchReportsConflict() {
        writeIni("Scripts=Data\\Scripts.rvdata2")
        assertEquals(
            MkxpRgssDetection.Resolved(MkxpRgssVersion.RGSS3, MkxpRgssEvidence.SCRIPTS_RVDATA2),
            MkxpRgssMode.detect(dir, MkxpRgssVersion.RGSS3),
        )
        assertEquals(
            MkxpRgssDetection.Conflict(MkxpRgssVersion.RGSS3, MkxpRgssVersion.RGSS1),
            MkxpRgssMode.detect(dir, MkxpRgssVersion.RGSS1),
        )
    }

    @Test
    fun missingScriptsUsesArchiveSuffixHintAsEvidence() {
        writeIni(null)
        assertEquals(
            MkxpRgssDetection.Resolved(MkxpRgssVersion.RGSS3, MkxpRgssEvidence.METADATA_HINT),
            MkxpRgssMode.detect(dir, MkxpRgssVersion.RGSS3),
        )
        assertEquals(
            MkxpRgssDetection.Resolved(MkxpRgssVersion.RGSS2, MkxpRgssEvidence.METADATA_HINT),
            MkxpRgssMode.detect(dir, MkxpRgssVersion.RGSS2),
        )
        // 无 hint 时保持上游默认 RGSS1，不报冲突
        assertEquals(
            MkxpRgssDetection.Resolved(MkxpRgssVersion.RGSS1, MkxpRgssEvidence.SCRIPTS_MISSING),
            MkxpRgssMode.detect(dir, null),
        )
    }

    @Test
    fun parsesOnlyGameSectionAndLastScriptsKey() {
        val text = """
            ; comment
            [Other]
            Scripts=Data/ignored.rvdata2
            [Game]
            Title=测试
            Scripts=Data\first.rvdata
            Scripts=Data\final.rvdata2
        """.trimIndent()
        assertEquals("Data/final.rvdata2", MkxpRgssMode.parseGameScripts(text))
        assertEquals(null, MkxpRgssMode.parseGameScripts("[Other]\nScripts=Data/a.rxdata"))
    }

    private fun writeIni(scriptsLine: String?) {
        val text = buildString {
            appendLine("[Game]")
            appendLine("Title=Probe")
            if (scriptsLine != null) appendLine(scriptsLine)
        }
        File(dir, "Game.ini").writeText(text, Charsets.ISO_8859_1)
    }

    @Test
    fun decodesUtf16LeGameIniFromRealXpTool() {
        val text = "[Game]\r\nLibrary=RGSS102J.dll\r\nScripts=Data\\Scripts.rvdata2\r\nTitle=勇者物語\r\n"
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)
        File(dir, "Game.ini").writeBytes(bytes)
        assertEquals(
            MkxpRgssDetection.Resolved(MkxpRgssVersion.RGSS3, MkxpRgssEvidence.SCRIPTS_RVDATA2),
            MkxpRgssMode.detect(dir),
        )
        File(dir, "Game.ini").writeBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) +
            "[Game]\r\nScripts=Data\\Scripts.rxdata\r\n".toByteArray(Charsets.UTF_16LE))
        assertEquals(
            MkxpRgssDetection.Resolved(MkxpRgssVersion.RGSS1, MkxpRgssEvidence.SCRIPTS_OTHER_EXTENSION),
            MkxpRgssMode.detect(dir),
        )
    }

    @Test
    fun decodesUtf16BeAndUtf8BomGameIni() {
        val be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) +
            "[Game]\r\nScripts=Data\\Scripts.rvdata\r\n".toByteArray(Charsets.UTF_16BE)
        File(dir, "Game.ini").writeBytes(be)
        assertEquals(
            MkxpRgssDetection.Resolved(MkxpRgssVersion.RGSS2, MkxpRgssEvidence.SCRIPTS_RVDATA),
            MkxpRgssMode.detect(dir),
        )
        val bomUtf8 = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            "[Game]\r\nScripts=Data\\Scripts.rvdata2\r\n".toByteArray(Charsets.UTF_8)
        File(dir, "Game.ini").writeBytes(bomUtf8)
        assertEquals(
            MkxpRgssDetection.Resolved(MkxpRgssVersion.RGSS3, MkxpRgssEvidence.SCRIPTS_RVDATA2),
            MkxpRgssMode.detect(dir),
        )
    }
}
