package com.tyranor.next.core.patch

import com.tyranor.next.core.patch.GamePatchErrorCode.ARCHIVE_EMPTY
import com.tyranor.next.core.patch.GamePatchErrorCode.ARCHIVE_INVALID
import com.tyranor.next.core.patch.GamePatchErrorCode.ARCHIVE_NAME_ENCODING
import com.tyranor.next.core.patch.GamePatchErrorCode.UNSAFE_PATH
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class GamePatchSourceTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val profile = GamePatchProfiles.ALICE_SOFT

    @Test
    fun stripsTheWrapperFolderAndIgnoresUnrelatedEntries() {
        val source = GamePatchSourceReader.read(
            zip(
                "说明.txt" to "readme",
                "截图/1.png" to "shot",
                "补丁/CHS.afa" to "patched",
                "补丁/Data/CG.afa" to "cg",
                "__MACOSX/补丁/._CHS.afa" to "junk",
                "补丁/setup.exe" to "exe",
            ),
            profile,
        )

        try {
            assertEquals("patch.zip", source.name)
            assertEquals(listOf("CHS.afa", "Data/CG.afa"), source.entries.map { it.path })
            assertEquals(4, source.skipped)
            assertEquals("patched", source.entries[0].open().use { it.readBytes().toString(Charsets.UTF_8) })
            assertEquals(7L, source.entries[0].size)
        } finally {
            source.close()
        }
    }

    @Test
    fun keepsAPathThatAlreadyMirrorsTheGameFolder() {
        val source = GamePatchSourceReader.read(zip("CHS.afa" to "a", "Data/CG.afa" to "b"), profile)
        try {
            assertEquals(listOf("CHS.afa", "Data/CG.afa"), source.entries.map { it.path })
        } finally {
            source.close()
        }
    }

    @Test
    fun decodesGbkEntryNames() {
        val source = GamePatchSourceReader.read(zip("汉化补丁/数据.ain" to "ain", charset = Charset.forName("GBK")), profile)
        try {
            assertEquals(listOf("数据.ain"), source.entries.map { it.path })
        } finally {
            source.close()
        }
    }

    @Test
    fun decodesWesternEntryNames() {
        val source = GamePatchSourceReader.read(
            zip("Défi/Don’t Read.ain" to "ain", charset = Charset.forName("windows-1252")),
            profile,
        )
        try {
            assertEquals(listOf("Don’t Read.ain"), source.entries.map { it.path })
        } finally {
            source.close()
        }
    }

    @Test
    fun refusesEntriesThatEscapeTheArchiveWhateverTheyAre() {
        assertCode(UNSAFE_PATH) { GamePatchSourceReader.read(zip("../evil.afa" to "x"), profile) }
        assertCode(UNSAFE_PATH) { GamePatchSourceReader.read(zip("../notes.txt" to "x", "CHS.afa" to "a"), profile) }
        assertCode(UNSAFE_PATH) { GamePatchSourceReader.read(zip("C:/x.afa" to "x"), profile) }
    }

    @Test
    fun ignoresInvalidPathsOnUnrelatedEntriesButNotOnGameAssets() {
        val ignored = GamePatchSourceReader.read(zip("a/./b.txt" to "x", "CHS.afa" to "a"), profile)
        try {
            assertEquals(listOf("CHS.afa"), ignored.entries.map { it.path })
            assertEquals(1, ignored.skipped)
        } finally {
            ignored.close()
        }
        assertCode(UNSAFE_PATH) { GamePatchSourceReader.read(zip("a//CG.afa" to "x"), profile) }
    }

    @Test
    fun refusesGameAssetsWhoseNamesNoEncodingCanRead() {
        // 0x81 0x7F 在 UTF-8 / Shift-JIS / GBK / Windows-1252 下都不是合法字符
        val file = File(temporary.newFolder(), "bad.zip")
        ZipOutputStream(file.outputStream(), Charsets.ISO_8859_1).use { out ->
            out.putNextEntry(ZipEntry("\u0081\u007F.afa"))
            out.write(byteArrayOf(1))
            out.closeEntry()
        }

        assertCode(ARCHIVE_NAME_ENCODING) { GamePatchSourceReader.read(file, profile) }
    }

    @Test
    fun rejectsFilesThatAreNotZipArchives() {
        val file = File(temporary.newFolder(), "patch.7z").apply { writeText("7z") }

        assertCode(ARCHIVE_INVALID) { GamePatchSourceReader.read(file, profile) }
    }

    @Test
    fun rejectsPackagesWithoutInstallableFiles() {
        assertCode(ARCHIVE_EMPTY) { GamePatchSourceReader.read(zip("Setup.exe" to "x"), profile) }
        assertCode(ARCHIVE_EMPTY) { GamePatchSourceReader.read(zip("savedata/slot.asd" to "x", ".DS_Store" to "y"), profile) }
    }

    @Test
    fun theDisplayNameIsWhatTheUserPickedNotTheStagingFolderName() {
        // 目录来源经 SAF 暂存后统一叫 input_dir，记录与界面要显示用户选的那个名字
        val dir = File(temporary.newFolder(), "input_dir").apply { mkdirs() }
        File(dir, "CHS.TBL").writeText("tbl")

        val source = GamePatchSourceReader.read(dir, profile, displayName = "汉化补丁")
        try {
            assertEquals("汉化补丁", source.name)
        } finally {
            source.close()
        }
        // 没有给显示名时退回目录名
        val fallback = GamePatchSourceReader.read(dir, profile)
        try {
            assertEquals("input_dir", fallback.name)
        } finally {
            fallback.close()
        }
    }

    @Test
    fun readsAFolderTheSameWayAsAnArchive() {
        val dir = File(temporary.newFolder(), "补丁")
        File(dir, "Data").mkdirs()
        File(dir, "Data/CG.afa").writeText("cg")
        File(dir, "说明.txt").writeText("r")
        File(dir, ".DS_Store").writeText("d")

        val source = GamePatchSourceReader.read(dir, profile)
        assertEquals("补丁", source.name)
        // 目录遍历的次序取决于文件系统，比较前先排序
        assertEquals(listOf("Data/CG.afa", "说明.txt"), source.entries.map { it.path }.sorted())
        assertEquals(1, source.skipped)
        assertEquals("cg", source.entries.first { it.path == "Data/CG.afa" }.open().use { it.readBytes().toString(Charsets.UTF_8) })
        source.close()
    }

    private fun zip(vararg entries: Pair<String, String>, charset: Charset = Charsets.UTF_8): File {
        val file = File(temporary.newFolder(), "patch.zip")
        ZipOutputStream(file.outputStream().buffered(), charset).use { out ->
            for ((name, text) in entries) {
                out.putNextEntry(ZipEntry(name))
                out.write(text.toByteArray(Charsets.UTF_8))
                out.closeEntry()
            }
        }
        return file
    }

    @Test
    fun anArchiveWithTooManyEntriesIsRejectedWhileEnumerating() {
        // 条目数在枚举过程中就卡住：先 toList() 再判会让恶意包在判之前把内存吃掉
        val zip = File(temporary.root, "many.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            repeat(20_001) { index ->
                out.putNextEntry(ZipEntry("f$index.txt"))
                out.write(0)
                out.closeEntry()
            }
        }

        assertCode(ARCHIVE_INVALID) { GamePatchSourceReader.read(zip, GamePatchProfiles.ALICE_SOFT) }
    }

    private fun assertCode(code: GamePatchErrorCode, block: () -> Unit) {
        assertEquals(code, assertThrows(GamePatchException::class.java, block).code)
    }
}
