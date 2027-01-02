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
            ),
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
            ),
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
                ),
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
            ),
        )
        val android = file.readText().substringAfter("[ANDROID]")
        assertEquals(listOf("CHARSET = Shift_JIS"), android.lines().filter { it.startsWith("CHARSET") })
    }

    @Test
    fun needsBasePatchRecognizesShiftJisBootPath() {
        val sjis = Charset.forName("Shift_JIS")
        val ini = "[ANDROID]\nCHARSET = Shift_JIS\nBOOT = system/日本語/first.iet\n"
        File(folder.root, "system.ini").writeBytes(ini.toByteArray(sjis))
        File(folder.root, "data.pfs").writeBytes(byteArrayOf(0x70, 0x66, 0x37))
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
        File(folder.root, "data.pfs").writeBytes(byteArrayOf(0x70, 0x66, 0x37))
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
            ),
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
            ),
        )

        val result = String(File(folder.root, "system.ini").readBytes(), sjis)
        assertTrue(result.contains("; 日本語コメント"))
    }

    private fun writePfs(entries: Map<String, ByteArray>) {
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
        val file = File(folder.root, "data.pfs")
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
}
